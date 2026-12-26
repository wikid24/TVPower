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
) {
    val hasValidDuration: Boolean get() = durationMs > 0L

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
