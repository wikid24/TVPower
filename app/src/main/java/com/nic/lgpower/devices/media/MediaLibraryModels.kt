package com.nic.lgpower.devices.media

/** High-level category of a media library section (Movies, TV Shows, Music, Recent). */
enum class MediaSectionKind {
    RECENT,
    MOVIES,
    SHOWS,
    MUSIC,
    OTHER,
}

/** Concrete type of a browsable or playable media item across Kodi, Plex, and Jellyfin. */
enum class MediaItemKind {
    MOVIE,
    SHOW,
    SEASON,
    EPISODE,
    ALBUM,
    TRACK,
    OTHER;

    val isContainer: Boolean get() = this == SHOW || this == SEASON
}

data class MediaLibrarySection(
    val id: String,
    val title: String,
    val kind: MediaSectionKind,
)

/**
 * Pure-Kotlin helpers for pinned Plex & Jellyfin Library Shortcuts that sit in the idle top slot
 * and open the Library Browser directly to a chosen section.
 */
object MediaLibraryShortcuts {
    const val ID_PREFIX = "media_lib:"

    fun shortcutIdFor(sectionId: String): String = "$ID_PREFIX$sectionId"

    fun parseSectionId(appId: String?): String? {
        if (appId == null || !appId.startsWith(ID_PREFIX)) return null
        return appId.removePrefix(ID_PREFIX).takeIf { it.isNotBlank() }
    }

    fun defaultShortcuts(): List<com.nic.lgpower.core.DeviceApp> = listOf(
        com.nic.lgpower.core.DeviceApp(shortcutIdFor("recent"), "Recent"),
        com.nic.lgpower.core.DeviceApp(shortcutIdFor("movies"), "Movies"),
        com.nic.lgpower.core.DeviceApp(shortcutIdFor("shows"), "TV Shows"),
        com.nic.lgpower.core.DeviceApp(shortcutIdFor("music"), "Music"),
    )

    fun fromSections(sections: List<MediaLibrarySection>): List<com.nic.lgpower.core.DeviceApp> =
        sections.map { sec ->
            com.nic.lgpower.core.DeviceApp(
                id = shortcutIdFor(sec.id),
                title = sec.title,
            )
        }

    /**
     * Resolves a shortcut's target section ID against the server's actual [sections] list:
     * matches exact ID first, then semantic kind (`movies`/`shows`/`music`/`recent`), falling
     * back to the first available section.
     */
    fun resolveSectionId(sections: List<MediaLibrarySection>, requestedId: String?): String? {
        if (sections.isEmpty()) return null
        val req = requestedId?.trim().orEmpty()
        if (req.isEmpty()) return sections.first().id
        sections.firstOrNull { it.id.equals(req, ignoreCase = true) }?.let { return it.id }
        val targetKind = when (req.lowercase(java.util.Locale.ROOT)) {
            "recent" -> MediaSectionKind.RECENT
            "movies" -> MediaSectionKind.MOVIES
            "shows", "tv", "tvshows" -> MediaSectionKind.SHOWS
            "music" -> MediaSectionKind.MUSIC
            else -> null
        }
        if (targetKind != null) {
            sections.firstOrNull { it.kind == targetKind }?.let { return it.id }
        }
        return sections.first().id
    }
}

data class MediaLibraryItem(
    val id: String,
    val title: String,
    val subtitle: String = "",
    val year: Int? = null,
    val runtimeMinutes: Int? = null,
    val rating: String? = null,
    val overview: String = "",
    val kind: MediaItemKind,
    val posterUrl: String? = null,
    val playKey: String = id,
    val parentId: String? = null,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val authHeader: String? = null,
    val plexToken: String? = null,
)

data class MediaLibraryResult<T>(
    val items: List<T>,
    val error: String? = null,
    val needsServerSetup: Boolean = false,
)

/**
 * Unified Now Playing state with scrubbing position & artwork shared across Kodi, Plex, and Jellyfin.
 */
data class MediaNowPlaying(
    val title: String,
    val subtitle: String = "",
    val playing: Boolean = true,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val posterUrl: String? = null,
    val authHeader: String? = null,
    val plexToken: String? = null,
    val canSeek: Boolean = true,
    val playerId: Int = 1,
    val mediaType: String = "video",
    val overview: String = "",
    val year: Int? = null,
    val runtimeMinutes: Int? = null,
    val rating: String? = null,
    val genres: String = "",
) {
    val hasValidDuration: Boolean get() = durationMs > 0L
    val hasDetails: Boolean
        get() = overview.isNotBlank() || year != null || runtimeMinutes != null ||
            !rating.isNullOrBlank() || genres.isNotBlank()

    companion object {
        fun formatTime(ms: Long): String {
            val totalSec = (ms.coerceAtLeast(0L) / 1000L)
            val hours = totalSec / 3600L
            val mins = (totalSec % 3600L) / 60L
            val secs = totalSec % 60L
            return if (hours > 0L) {
                String.format(java.util.Locale.US, "%d:%02d:%02d", hours, mins, secs)
            } else {
                String.format(java.util.Locale.US, "%d:%02d", mins, secs)
            }
        }
    }
}

/** Kind of selectable playback track (Subtitles or Audio). */
enum class MediaTrackKind {
    SUBTITLE,
    AUDIO,
}

/**
 * Unified selectable subtitle or audio track shared across Kodi, Plex, and Jellyfin.
 */
data class MediaTrack(
    val id: String,
    val kind: MediaTrackKind,
    val title: String,
    val detail: String = "",
    val language: String = "",
    val isDefault: Boolean = false,
    val isForced: Boolean = false,
    val isHearingImpaired: Boolean = false,
    val isActive: Boolean = false,
)

/**
 * Snapshot of all selectable subtitle & audio tracks for the currently playing media item.
 */
data class MediaTracksResult(
    val mediaTitle: String = "",
    val subtitles: List<MediaTrack> = emptyList(),
    val audioTracks: List<MediaTrack> = emptyList(),
    val subtitlesEnabled: Boolean = false,
    val activeSubtitleId: String? = null,
    val activeAudioId: String? = null,
    val playerId: Int = 1,
    val mediaType: String = "video",
    val plexPartId: String? = null,
    val plexServerAddress: String? = null,
    val error: String? = null,
    val nothingPlaying: Boolean = false,
    val needsServerSetup: Boolean = false,
)

/** Shared pure-Kotlin helpers for formatting ISO language codes & channel layouts. */
object MediaTrackFormat {
    private val ISO_639_2_TO_NAME = mapOf(
        "eng" to "English",
        "fre" to "French", "fra" to "French",
        "spa" to "Spanish",
        "ger" to "German", "deu" to "German",
        "ita" to "Italian",
        "por" to "Portuguese",
        "jpn" to "Japanese",
        "kor" to "Korean",
        "chi" to "Chinese", "zho" to "Chinese",
        "rus" to "Russian",
        "ara" to "Arabic",
        "hin" to "Hindi",
        "dut" to "Dutch", "nld" to "Dutch",
        "pol" to "Polish",
        "swe" to "Swedish",
        "nor" to "Norwegian",
        "dan" to "Danish",
        "fin" to "Finnish",
        "tur" to "Turkish",
        "cze" to "Czech", "ces" to "Czech",
        "hun" to "Hungarian",
        "rum" to "Romanian", "ron" to "Romanian",
        "gre" to "Greek", "ell" to "Greek",
        "heb" to "Hebrew",
        "tha" to "Thai",
        "vie" to "Vietnamese",
        "ind" to "Indonesian",
        "ukr" to "Ukrainian",
        "und" to "Unknown",
    )

    fun languageName(raw: String?): String {
        val code = raw?.trim().orEmpty()
        if (code.isEmpty()) return ""
        val lower = code.lowercase(java.util.Locale.ROOT)
        ISO_639_2_TO_NAME[lower]?.let { return it }
        if (lower.length == 2 && lower[0] in 'a'..'z' && lower[1] in 'a'..'z') {
            val display = runCatching {
                java.util.Locale.Builder().setLanguage(lower).build()
                    .getDisplayLanguage(java.util.Locale.ENGLISH)
            }.getOrNull()
            if (!display.isNullOrBlank() && !display.equals(lower, ignoreCase = true)) return display
        }
        return code.replaceFirstChar { if (it.isLowerCase()) it.titlecase(java.util.Locale.ROOT) else it.toString() }
    }

    fun channelLayout(channels: Int): String = when (channels) {
        1 -> "Mono"
        2 -> "2.0"
        6 -> "5.1"
        8 -> "7.1"
        in 3..16 -> "${channels}ch"
        else -> ""
    }
}

/**
 * Offline sample subtitle & audio tracks for Developer Preview Demo Mode (10 subtitles + 4 audio
 * tracks so both the search filter bar and instant switching can be previewed offline).
 */
object MediaTracksDemoData {
    fun sample(mediaTitle: String, activeSubId: String? = "0", activeAudioId: String? = "a0"): MediaTracksResult {
        val subs = listOf(
            MediaTrack("0", MediaTrackKind.SUBTITLE, "English", "SRT", "English", isDefault = true),
            MediaTrack("1", MediaTrackKind.SUBTITLE, "English", "SDH · PGS", "English", isHearingImpaired = true),
            MediaTrack("2", MediaTrackKind.SUBTITLE, "English", "Forced · SRT", "English", isForced = true),
            MediaTrack("3", MediaTrackKind.SUBTITLE, "French", "SRT", "French"),
            MediaTrack("4", MediaTrackKind.SUBTITLE, "French", "Forced · SRT", "French", isForced = true),
            MediaTrack("5", MediaTrackKind.SUBTITLE, "Spanish", "ASS", "Spanish"),
            MediaTrack("6", MediaTrackKind.SUBTITLE, "German", "PGS", "German"),
            MediaTrack("7", MediaTrackKind.SUBTITLE, "Italian", "SRT", "Italian"),
            MediaTrack("8", MediaTrackKind.SUBTITLE, "Japanese", "ASS", "Japanese"),
            MediaTrack("9", MediaTrackKind.SUBTITLE, "Korean", "SRT", "Korean"),
        ).map { it.copy(isActive = activeSubId != null && it.id == activeSubId) }

        val audio = listOf(
            MediaTrack("a0", MediaTrackKind.AUDIO, "English", "TrueHD Atmos · 7.1", "English", isDefault = true),
            MediaTrack("a1", MediaTrackKind.AUDIO, "English", "AC3 · 5.1", "English"),
            MediaTrack("a2", MediaTrackKind.AUDIO, "French", "EAC3 · 5.1", "French"),
            MediaTrack("a3", MediaTrackKind.AUDIO, "Japanese", "DTS-HD MA · 5.1", "Japanese"),
        ).map { it.copy(isActive = it.id == activeAudioId) }

        return MediaTracksResult(
            mediaTitle = mediaTitle,
            subtitles = subs,
            audioTracks = audio,
            subtitlesEnabled = activeSubId != null,
            activeSubtitleId = activeSubId,
            activeAudioId = activeAudioId,
        )
    }
}

/**
 * Offline sample library data used strictly in Developer Preview Demo Mode so users can explore
 * the full Kodi / Plex / Jellyfin Library Browser UX without a live media server.
 */
object MediaLibraryDemoData {
    val sections: List<MediaLibrarySection> = listOf(
        MediaLibrarySection("recent", "Recent", MediaSectionKind.RECENT),
        MediaLibrarySection("movies", "Movies", MediaSectionKind.MOVIES),
        MediaLibrarySection("shows", "TV Shows", MediaSectionKind.SHOWS),
        MediaLibrarySection("music", "Music", MediaSectionKind.MUSIC),
    )

    private val movies = listOf(
        MediaLibraryItem(
            id = "demo_m1",
            title = "Blade Runner 2049",
            subtitle = "Sci-Fi · 4K HDR",
            year = 2017,
            runtimeMinutes = 164,
            rating = "8.0",
            overview = "A young blade runner's discovery of a long-buried secret leads him to track down former blade runner Rick Deckard.",
            kind = MediaItemKind.MOVIE,
        ),
        MediaLibraryItem(
            id = "demo_m2",
            title = "Dune: Part Two",
            subtitle = "Sci-Fi · Atmos",
            year = 2024,
            runtimeMinutes = 166,
            rating = "8.6",
            overview = "Paul Atreides unites with the Fremen while on a warpath of revenge against the conspirators who destroyed his family.",
            kind = MediaItemKind.MOVIE,
        ),
        MediaLibraryItem(
            id = "demo_m3",
            title = "Interstellar",
            subtitle = "Adventure · IMAX",
            year = 2014,
            runtimeMinutes = 169,
            rating = "8.7",
            overview = "A team of explorers travel through a wormhole in space in an attempt to ensure humanity's survival.",
            kind = MediaItemKind.MOVIE,
        ),
        MediaLibraryItem(
            id = "demo_m4",
            title = "Mad Max: Fury Road",
            subtitle = "Action · 4K HDR",
            year = 2015,
            runtimeMinutes = 120,
            rating = "8.1",
            overview = "In a post-apocalyptic wasteland, a woman rebels against a tyrannical ruler in search for her homeland.",
            kind = MediaItemKind.MOVIE,
        ),
    )

    private val shows = listOf(
        MediaLibraryItem(
            id = "demo_s1",
            title = "Severance",
            subtitle = "2 Seasons",
            year = 2022,
            rating = "8.7",
            overview = "Mark leads a team of office workers whose memories have been surgically divided between their work and personal lives.",
            kind = MediaItemKind.SHOW,
        ),
        MediaLibraryItem(
            id = "demo_s2",
            title = "The Expanse",
            subtitle = "6 Seasons",
            year = 2015,
            rating = "8.5",
            overview = "In the 24th century, a disparate band of antiheroes unravel a vast conspiracy that threatens the Solar System.",
            kind = MediaItemKind.SHOW,
        ),
    )

    private val albums = listOf(
        MediaLibraryItem(
            id = "demo_a1",
            title = "Random Access Memories",
            subtitle = "Daft Punk",
            year = 2013,
            runtimeMinutes = 74,
            kind = MediaItemKind.ALBUM,
        ),
        MediaLibraryItem(
            id = "demo_a2",
            title = "TRON: Legacy",
            subtitle = "Daft Punk",
            year = 2010,
            runtimeMinutes = 58,
            kind = MediaItemKind.ALBUM,
        ),
    )

    fun itemsForSection(sectionId: String): List<MediaLibraryItem> = when (sectionId) {
        "movies" -> movies
        "shows" -> shows
        "music" -> albums
        else -> listOf(movies[1], shows[0], movies[0], albums[0])
    }

    fun childrenFor(item: MediaLibraryItem): List<MediaLibraryItem> = when (item.kind) {
        MediaItemKind.SHOW -> listOf(
            MediaLibraryItem(
                id = "${item.id}_season_1",
                title = "Season 1",
                subtitle = item.title,
                kind = MediaItemKind.SEASON,
                parentId = item.id,
                seasonNumber = 1,
            ),
            MediaLibraryItem(
                id = "${item.id}_season_2",
                title = "Season 2",
                subtitle = item.title,
                kind = MediaItemKind.SEASON,
                parentId = item.id,
                seasonNumber = 2,
            ),
        )
        MediaItemKind.SEASON -> {
            val s = item.seasonNumber ?: 1
            listOf(
                MediaLibraryItem(
                    id = "${item.id}_ep_1",
                    title = "Pilot",
                    subtitle = item.subtitle,
                    runtimeMinutes = 52,
                    overview = "The opening chapter sets everything in motion.",
                    kind = MediaItemKind.EPISODE,
                    seasonNumber = s,
                    episodeNumber = 1,
                ),
                MediaLibraryItem(
                    id = "${item.id}_ep_2",
                    title = "Half Loop",
                    subtitle = item.subtitle,
                    runtimeMinutes = 48,
                    overview = "New questions emerge as the team digs deeper.",
                    kind = MediaItemKind.EPISODE,
                    seasonNumber = s,
                    episodeNumber = 2,
                ),
                MediaLibraryItem(
                    id = "${item.id}_ep_3",
                    title = "In Perpetuity",
                    subtitle = item.subtitle,
                    runtimeMinutes = 55,
                    overview = "Unexpected discoveries raise the stakes.",
                    kind = MediaItemKind.EPISODE,
                    seasonNumber = s,
                    episodeNumber = 3,
                ),
            )
        }
        else -> emptyList()
    }

    fun search(query: String): List<MediaLibraryItem> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        return (movies + shows + albums).filter {
            it.title.lowercase().contains(q) || it.subtitle.lowercase().contains(q)
        }
    }
}
