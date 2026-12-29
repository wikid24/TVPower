package com.nic.lgpower.devices.appletv

import java.util.UUID

internal class PairingException(
    message: String,
    val errorCode: Int? = null,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * Long-term HAP pairing credentials (`ltpk:ltsk:atvId:clientId` hex, `pyatv`-compatible format).
 *
 * Stored per-phone in `appletv_creds_<deviceId>` (excluded from `.tvpower` backups) so two phones
 * paired to the same Apple TV never collide on `clientId` and private keys never leave the device.
 */
internal data class HapCredentials(
    val ltpk: ByteArray,
    val ltsk: ByteArray,
    val atvId: ByteArray,
    val clientId: ByteArray,
) {
    fun serialize(): String =
        listOf(ltpk, ltsk, atvId, clientId).joinToString(":") { it.toHex() }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HapCredentials) return false
        return ltpk.contentEquals(other.ltpk) &&
            ltsk.contentEquals(other.ltsk) &&
            atvId.contentEquals(other.atvId) &&
            clientId.contentEquals(other.clientId)
    }

    override fun hashCode(): Int {
        var result = ltpk.contentHashCode()
        result = 31 * result + ltsk.contentHashCode()
        result = 31 * result + atvId.contentHashCode()
        result = 31 * result + clientId.contentHashCode()
        return result
    }

    companion object {
        fun parse(raw: String?): HapCredentials? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.trim().split(":")
            if (parts.size != 4) return null
            return try {
                val ltpk = parts[0].hexToBytes()
                val ltsk = parts[1].hexToBytes()
                val atvId = parts[2].hexToBytes()
                val clientId = parts[3].hexToBytes()
                if (ltpk.size != 32 || ltsk.size != 32 || atvId.isEmpty() || clientId.isEmpty()) {
                    null
                } else {
                    HapCredentials(ltpk, ltsk, atvId, clientId)
                }
            } catch (_: Exception) {
                null
            }
        }
    }
}

internal data class CompanionSessionKeys(
    val outputKey: ByteArray,
    val inputKey: ByteArray,
)

/**
 * Transport-free HAP Pair-Setup state machine (M1–M6 with 4-digit PIN).
 */
internal class HapPairSetup(
    private val displayName: String,
    private val ltsk: ByteArray = AppleTvCrypto.randomBytes(32),
    private val pairingId: ByteArray = UUID.randomUUID().toString().toByteArray(Charsets.UTF_8),
) {
    private var srp: HapSrpClient? = null
    private var encryptKey: ByteArray? = null

    /** M1: starts Pair-Setup so Apple TV displays a 4-digit PIN. */
    fun buildM1(): Map<String, Any?> = authMessage(
        TlvTag.METHOD to byteArrayOf(0x00),
        TlvTag.SEQ_NO to byteArrayOf(0x01),
    )

    /** M3: processes M2 (salt + server public key) with the user-entered 4-digit [pin]. */
    fun buildM3(m2: Map<Any?, Any?>, pin: String): Map<String, Any?> {
        val tlv = readPairingData(m2, expectedState = 0x02)
        val salt = tlv[TlvTag.SALT] ?: throw PairingException("Missing SRP salt in M2")
        val serverPub = tlv[TlvTag.PUBLIC_KEY] ?: throw PairingException("Missing SRP public key in M2")

        val client = HapSrpClient("Pair-Setup", pin)
        try {
            client.processServerParams(serverPub, salt)
        } catch (e: IllegalArgumentException) {
            throw PairingException("Invalid SRP server parameters", cause = e)
        }
        srp = client

        return authMessage(
            TlvTag.SEQ_NO to byteArrayOf(0x03),
            TlvTag.PUBLIC_KEY to client.publicKey,
            TlvTag.PROOF to client.clientProof,
        )
    }

    /** M5: verifies M4 server proof (wrong PIN fails here) and returns encrypted controller identity. */
    fun buildM5(m4: Map<Any?, Any?>): Map<String, Any?> {
        val tlv = readPairingData(m4, expectedState = 0x04)
        val client = srp ?: error("buildM3 must be called before buildM5")
        val serverProof = tlv[TlvTag.PROOF] ?: throw PairingException("Missing server proof in M4")
        if (!client.verifyServerProof(serverProof)) {
            throw PairingException("Wrong PIN (server proof mismatch)", errorCode = TlvErrorCode.AUTHENTICATION)
        }

        val ltpk = AppleTvCrypto.ed25519PublicKey(ltsk)
        val controllerX = AppleTvCrypto.hkdfSha512(
            "Pair-Setup-Controller-Sign-Salt",
            "Pair-Setup-Controller-Sign-Info",
            client.sessionKey,
        )
        val signature = AppleTvCrypto.ed25519Sign(ltsk, controllerX + pairingId + ltpk)
        val innerTlv = Tlv8.write(
            linkedMapOf(
                TlvTag.IDENTIFIER to pairingId,
                TlvTag.PUBLIC_KEY to ltpk,
                TlvTag.SIGNATURE to signature,
                TlvTag.NAME to Opack.pack(mapOf("name" to displayName)),
            ),
        )

        val sessionEncryptKey = AppleTvCrypto.hkdfSha512(
            "Pair-Setup-Encrypt-Salt",
            "Pair-Setup-Encrypt-Info",
            client.sessionKey,
        )
        encryptKey = sessionEncryptKey
        val encrypted = AppleTvCrypto.chaChaEncrypt(
            sessionEncryptKey,
            AppleTvCrypto.padNonce("PS-Msg05"),
            innerTlv,
        )
        return authMessage(
            TlvTag.SEQ_NO to byteArrayOf(0x05),
            TlvTag.ENCRYPTED_DATA to encrypted,
        )
    }

    /** M6: decrypts and verifies Apple TV's long-term Ed25519 identity and returns [HapCredentials]. */
    fun finishM6(m6: Map<Any?, Any?>): HapCredentials {
        val tlv = readPairingData(m6, expectedState = 0x06)
        val client = srp ?: error("buildM3 must be called before finishM6")
        val sessionEncryptKey = encryptKey ?: error("buildM5 must be called before finishM6")
        val encrypted = tlv[TlvTag.ENCRYPTED_DATA] ?: throw PairingException("Missing encrypted data in M6")

        val decrypted = try {
            AppleTvCrypto.chaChaDecrypt(
                sessionEncryptKey,
                AppleTvCrypto.padNonce("PS-Msg06"),
                encrypted,
            )
        } catch (e: Exception) {
            throw PairingException("Failed to decrypt M6 response", cause = e)
        }

        val deviceTlv = try {
            Tlv8.read(decrypted)
        } catch (e: Exception) {
            throw PairingException("Malformed inner TLV in M6", cause = e)
        }

        val atvId = deviceTlv[TlvTag.IDENTIFIER]?.takeIf { it.isNotEmpty() }
            ?: throw PairingException("Missing accessory ID in M6")
        val atvLtpk = deviceTlv[TlvTag.PUBLIC_KEY] ?: throw PairingException("Missing accessory public key in M6")
        val signature = deviceTlv[TlvTag.SIGNATURE] ?: throw PairingException("Missing accessory signature in M6")

        val accessoryX = AppleTvCrypto.hkdfSha512(
            "Pair-Setup-Accessory-Sign-Salt",
            "Pair-Setup-Accessory-Sign-Info",
            client.sessionKey,
        )
        if (!AppleTvCrypto.ed25519Verify(atvLtpk, accessoryX + atvId + atvLtpk, signature)) {
            throw PairingException("Accessory Ed25519 signature invalid in M6")
        }

        return HapCredentials(
            ltpk = atvLtpk,
            ltsk = ltsk.copyOf(),
            atvId = atvId,
            clientId = pairingId.copyOf(),
        )
    }

    private fun authMessage(vararg items: Pair<Int, ByteArray>): Map<String, Any?> = linkedMapOf(
        PAIRING_DATA_KEY to Tlv8.write(linkedMapOf(*items)),
        "_pwTy" to 1L,
    )
}

/**
 * Transport-free HAP Pair-Verify state machine (M1–M4) using stored [HapCredentials].
 */
internal class HapPairVerify(
    private val credentials: HapCredentials,
    private val ephemeralPrivate: ByteArray = AppleTvCrypto.randomBytes(32),
) {
    private val ephemeralPublic: ByteArray = AppleTvCrypto.x25519PublicKey(ephemeralPrivate)
    private var sharedSecret: ByteArray? = null

    /** M1: sends ephemeral X25519 public key with `_auTy = 4`. */
    fun buildM1(): Map<String, Any?> = linkedMapOf(
        PAIRING_DATA_KEY to Tlv8.write(
            linkedMapOf(
                TlvTag.SEQ_NO to byteArrayOf(0x01),
                TlvTag.PUBLIC_KEY to ephemeralPublic,
            ),
        ),
        "_auTy" to 4L,
    )

    /** M3: verifies Apple TV's Ed25519 signature from M2 and returns encrypted controller signature. */
    fun buildM3(m2: Map<Any?, Any?>): Map<String, Any?> {
        val tlv = readPairingData(m2, expectedState = 0x02)
        val serverPub = tlv[TlvTag.PUBLIC_KEY] ?: throw PairingException("Missing server X25519 key in PV M2")
        val encrypted = tlv[TlvTag.ENCRYPTED_DATA] ?: throw PairingException("Missing encrypted data in PV M2")
        if (serverPub.size != 32) throw PairingException("Invalid server X25519 key size")

        val shared = AppleTvCrypto.x25519SharedSecret(ephemeralPrivate, serverPub)
        sharedSecret = shared

        val sessionKey = AppleTvCrypto.hkdfSha512(
            "Pair-Verify-Encrypt-Salt",
            "Pair-Verify-Encrypt-Info",
            shared,
        )
        val decrypted = try {
            AppleTvCrypto.chaChaDecrypt(sessionKey, AppleTvCrypto.padNonce("PV-Msg02"), encrypted)
        } catch (e: Exception) {
            throw PairingException("Failed to decrypt PV M2", cause = e)
        }

        val inner = try {
            Tlv8.read(decrypted)
        } catch (e: Exception) {
            throw PairingException("Malformed inner TLV in PV M2", cause = e)
        }
        val identifier = inner[TlvTag.IDENTIFIER] ?: throw PairingException("Missing identifier in PV M2")
        val signature = inner[TlvTag.SIGNATURE] ?: throw PairingException("Missing signature in PV M2")
        if (identifier.size != credentials.atvId.size ||
            !com.nic.lgpower.core.crypto.ChaCha20Poly1305.constantTimeEquals(
                identifier,
                0,
                credentials.atvId,
                0,
                identifier.size,
            )
        ) {
            throw PairingException("Apple TV identifier mismatch in PV M2", errorCode = TlvErrorCode.AUTHENTICATION)
        }

        val deviceInfo = serverPub + identifier + ephemeralPublic
        if (!AppleTvCrypto.ed25519Verify(credentials.ltpk, deviceInfo, signature)) {
            throw PairingException("Apple TV signature verification failed", errorCode = TlvErrorCode.AUTHENTICATION)
        }

        val clientInfo = ephemeralPublic + credentials.clientId + serverPub
        val clientSignature = AppleTvCrypto.ed25519Sign(credentials.ltsk, clientInfo)
        val m3Inner = Tlv8.write(
            linkedMapOf(
                TlvTag.IDENTIFIER to credentials.clientId,
                TlvTag.SIGNATURE to clientSignature,
            ),
        )
        val m3Encrypted = AppleTvCrypto.chaChaEncrypt(sessionKey, AppleTvCrypto.padNonce("PV-Msg03"), m3Inner)

        return linkedMapOf(
            PAIRING_DATA_KEY to Tlv8.write(
                linkedMapOf(
                    TlvTag.SEQ_NO to byteArrayOf(0x03),
                    TlvTag.ENCRYPTED_DATA to m3Encrypted,
                ),
            ),
        )
    }

    /** M4: confirms Apple TV accepted M3 and derives bidirectional Companion Link AEAD keys. */
    fun finishM4(m4: Map<Any?, Any?>): CompanionSessionKeys {
        readPairingData(m4, expectedState = 0x04)
        val shared = sharedSecret ?: error("buildM3 must be called before finishM4")
        return CompanionSessionKeys(
            outputKey = AppleTvCrypto.hkdfSha512("", "ClientEncrypt-main", shared),
            inputKey = AppleTvCrypto.hkdfSha512("", "ServerEncrypt-main", shared),
        )
    }
}

internal const val PAIRING_DATA_KEY = "_pd"

internal fun readPairingData(
    message: Map<Any?, Any?>,
    expectedState: Int? = null,
): Map<Int, ByteArray> {
    val raw = message[PAIRING_DATA_KEY] as? ByteArray
        ?: throw PairingException("Missing pairing data (_pd) in response")
    val tlv = try {
        Tlv8.read(raw)
    } catch (e: Exception) {
        throw PairingException("Malformed TLV8 in pairing data", cause = e)
    }
    tlv[TlvTag.ERROR]?.let { err ->
        val code = if (err.isNotEmpty()) err[0].toInt() and 0xFF else -1
        throw PairingException(TlvErrorCode.describe(code), errorCode = code)
    }
    if (expectedState != null) {
        val actual = tlv[TlvTag.SEQ_NO]?.firstOrNull()?.toInt()?.and(0xFF)
        if (actual != expectedState) {
            throw PairingException("Unexpected HAP state ${actual?.let { "0x${it.toString(16)}" } ?: "missing"} (expected 0x${expectedState.toString(16)})")
        }
    }
    return tlv
}

internal fun ByteArray.toHex(): String {
    val chars = CharArray(size * 2)
    val digits = "0123456789abcdef"
    for (i in indices) {
        val b = this[i].toInt() and 0xFF
        chars[i * 2] = digits[b ushr 4]
        chars[i * 2 + 1] = digits[b and 0x0F]
    }
    return String(chars)
}

internal fun String.hexToBytes(): ByteArray {
    require(length % 2 == 0) { "Hex string must have even length" }
    val out = ByteArray(length / 2)
    for (i in out.indices) {
        val hi = Character.digit(this[i * 2], 16)
        val lo = Character.digit(this[i * 2 + 1], 16)
        require(hi >= 0 && lo >= 0) { "Invalid hex character" }
        out[i] = ((hi shl 4) or lo).toByte()
    }
    return out
}
