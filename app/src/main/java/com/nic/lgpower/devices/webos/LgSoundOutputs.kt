package com.nic.lgpower.devices.webos

import java.util.Locale

/**
 * Canonical LG webOS `soundOutput` identifiers and display labels for switching audio routing
 * (TV Speaker, HDMI ARC/eARC, Optical, Bluetooth, Wired Headphones, Line Out, and dual outputs).
 *
 * Different webOS generations occasionally report aliases (e.g. `"optical"` vs `"external_optical"`,
 * `"external_earc"` vs `"external_arc"`) or model-specific outputs (e.g. `"external_wisa"`). This
 * helper matches known aliases to the canonical row so the active checkmark stays accurate while
 * preserving any unrecognized TV-reported output as an appended entry.
 */
internal object LgSoundOutputs {

    data class Labels(
        val tvSpeaker: String,
        val hdmiArc: String,
        val optical: String,
        val bluetooth: String,
        val headphones: String,
        val lineOut: String,
        val tvAndOptical: String,
        val tvAndHeadphones: String,
        val tvAndBluetooth: String,
    )

    private val ALIAS_TO_CANONICAL = mapOf(
        "external_earc" to "external_arc",
        "hdmi_arc" to "external_arc",
        "arc" to "external_arc",
        "optical" to "external_optical",
        "bluetooth" to "bt_soundbar",
        "bluetooth_speaker" to "bt_soundbar",
        "wired_headphone" to "headphone",
        "tv_speaker_optical" to "tv_external_speaker",
        "soundbar_optical" to "external_optical",
    )

    /** Normalizes a TV-reported output ID to its canonical list ID when it is a known alias. */
    fun canonicalId(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase(Locale.ROOT)
        return ALIAS_TO_CANONICAL[lower] ?: trimmed
    }

    /**
     * Builds the ordered list of `(outputId, label, isActive)` rows for the Audio Output picker.
     * If [currentOutput] is non-empty and not in the standard list (after alias resolution),
     * it is appended with a formatted human-readable label so the active device is always visible.
     */
    fun itemsFor(currentOutput: String?, labels: Labels): List<Triple<String, String, Boolean>> {
        val base = listOf(
            "tv_speaker" to labels.tvSpeaker,
            "external_arc" to labels.hdmiArc,
            "external_optical" to labels.optical,
            "bt_soundbar" to labels.bluetooth,
            "headphone" to labels.headphones,
            "lineout" to labels.lineOut,
            "tv_external_speaker" to labels.tvAndOptical,
            "tv_speaker_headphone" to labels.tvAndHeadphones,
            "tv_speaker_bluetooth" to labels.tvAndBluetooth,
        )
        val normalizedCurrent = canonicalId(currentOutput)
        val rows = base.map { (id, label) ->
            Triple(id, label, normalizedCurrent != null && id.equals(normalizedCurrent, ignoreCase = true))
        }
        return if (normalizedCurrent != null && rows.none { it.third }) {
            rows + Triple(normalizedCurrent, formatUnknownLabel(normalizedCurrent), true)
        } else {
            rows
        }
    }

    /** Alternate IDs to retry if the TV rejects the primary output string on older/newer firmware. */
    fun fallbackIdsFor(outputId: String): List<String> = when (outputId) {
        "external_optical" -> listOf("optical")
        "bt_soundbar" -> listOf("bluetooth")
        "headphone" -> listOf("wired_headphone")
        else -> emptyList()
    }

    internal fun formatUnknownLabel(id: String): String =
        id.split('_', '-')
            .filter { it.isNotBlank() }
            .joinToString(" ") { part ->
                when (part.lowercase(Locale.ROOT)) {
                    "tv" -> "TV"
                    "arc" -> "ARC"
                    "earc" -> "eARC"
                    "hdmi" -> "HDMI"
                    "bt" -> "Bluetooth"
                    "wisa" -> "WiSA"
                    else -> part.replaceFirstChar { it.uppercase(Locale.ROOT) }
                }
            }
            .ifEmpty { id }
}
