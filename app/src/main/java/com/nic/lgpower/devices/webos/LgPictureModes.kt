package com.nic.lgpower.devices.webos

/**
 * Resolves the appropriate LG webOS `pictureMode` list for each HDMI signal dynamic range
 * (SDR, HDR10/HLG, or Dolby Vision).
 *
 * LG webOS uses completely separate internal mode ID namespaces per signal EOTF — sending an
 * SDR mode ID (such as `"normal"` or `"cinema"`) while the TV is receiving an HDR10 signal
 * (e.g. a Windows PC with HDR enabled) or Dolby Vision is silently ignored by the TV.
 * Newer webOS firmware also blocks reading `pictureMode` via `ssap://settings/getSystemSettings`,
 * so callers pair auto-detection (from `pictureMode` or `dimension.dynamicRange` when readable)
 * with a user-switchable SDR / HDR / Dolby Vision tab selector remembered per HDMI input.
 */
internal object LgPictureModes {

    enum class SignalRange {
        SDR, HDR, DOLBY_VISION;

        companion object {
            fun fromKey(key: String?): SignalRange? =
                entries.firstOrNull { it.name.equals(key?.trim(), ignoreCase = true) }
        }
    }

    data class Labels(
        val vivid: String,
        val standard: String,
        val eco: String,
        val cinemaHome: String,
        val cinema: String,
        val expertBright: String,
        val expertDark: String,
        val game: String,
        val filmmaker: String,
        val sports: String,
    )

    data class PickerModel(
        val range: SignalRange,
        val modes: List<Pair<String, String>>,
    )

    fun detectSignalRange(currentMode: String?): SignalRange {
        val id = currentMode?.trim().orEmpty()
        if (id.isEmpty()) return SignalRange.SDR
        val lower = id.lowercase()
        return when {
            lower.startsWith("dolby") -> SignalRange.DOLBY_VISION
            // "hdrEffect" is an SDR picture preset (fake HDR effect), NOT an HDR10 signal.
            lower.startsWith("hdr") && lower != "hdreffect" -> SignalRange.HDR
            else -> SignalRange.SDR
        }
    }

    fun detectSignalRangeFromDimension(dynamicRange: String?): SignalRange? {
        val lower = dynamicRange?.trim()?.lowercase().orEmpty()
        if (lower.isEmpty()) return null
        return when {
            lower.contains("dolby") || lower == "dv" -> SignalRange.DOLBY_VISION
            lower.startsWith("hdr") || lower.contains("hlg") -> SignalRange.HDR
            lower.startsWith("sdr") -> SignalRange.SDR
            else -> null
        }
    }

    fun resolveInitialRange(
        currentMode: String?,
        dimensionDynamicRange: String?,
        rememberedRange: SignalRange?,
    ): SignalRange {
        if (!currentMode.isNullOrBlank()) return detectSignalRange(currentMode)
        detectSignalRangeFromDimension(dimensionDynamicRange)?.let { return it }
        return rememberedRange ?: SignalRange.SDR
    }

    fun modesForRange(
        range: SignalRange,
        currentMode: String?,
        labels: Labels,
    ): List<Pair<String, String>> {
        val base = when (range) {
            SignalRange.DOLBY_VISION -> listOf(
                "dolbyHdrVivid" to labels.vivid,
                "dolbyHdrStandard" to labels.standard,
                "dolbyHdrCinemaBright" to labels.cinemaHome,
                "dolbyHdrCinema" to labels.cinema,
                "dolbyHdrGame" to labels.game,
                "dolbyHdrFilmMaker" to labels.filmmaker,
            )
            SignalRange.HDR -> listOf(
                "hdrVivid" to labels.vivid,
                "hdrStandard" to labels.standard,
                "hdrCinemaBright" to labels.cinemaHome,
                "hdrCinema" to labels.cinema,
                "hdrGame" to labels.game,
                "hdrFilmMaker" to labels.filmmaker,
            )
            SignalRange.SDR -> listOf(
                "vivid" to labels.vivid,
                "normal" to labels.standard,
                "eco" to labels.eco,
                "cinema" to labels.cinema,
                "expert1" to labels.expertBright,
                "expert2" to labels.expertDark,
                "game" to labels.game,
                "filmMaker" to labels.filmmaker,
                "sports" to labels.sports,
            )
        }
        val cur = currentMode?.trim().orEmpty()
        return if (cur.isNotEmpty() && detectSignalRange(cur) == range && base.none { it.first == cur }) {
            base + (cur to formatUnknownLabel(cur))
        } else {
            base
        }
    }

    fun modesFor(currentMode: String?, labels: Labels): PickerModel {
        val range = detectSignalRange(currentMode)
        return PickerModel(range = range, modes = modesForRange(range, currentMode, labels))
    }

    internal fun formatUnknownLabel(id: String): String {
        val stripped = id
            .removePrefix("dolbyHdr")
            .removePrefix("dolby")
            .removePrefix("hdr")
            .ifEmpty { id }
        val spaced = stripped.replace(Regex("([a-z])([A-Z])"), "$1 $2")
        return spaced.replaceFirstChar { it.uppercase() }
    }
}
