package com.nic.lgpower.devices.media

import android.content.Context
import com.nic.lgpower.core.CommandResult
import com.nic.lgpower.core.TvStore
import com.nic.lgpower.devices.jellyfin.JellyfinClient
import com.nic.lgpower.devices.kodi.KodiClient
import com.nic.lgpower.devices.plex.PlexClient

/** Unified repeat mode across Kodi, Plex, and Jellyfin playback controls. */
enum class MediaRepeatMode { OFF, ALL, ONE }

/**
 * Unified contract for rich media-center ecosystems (Kodi, Plex, Jellyfin) backing the shared
 * Library Browser, Now Playing scrub bar, Expanded Now Playing sheet, and Tracks sheet.
 *
 * Centralizes per-ecosystem API signatures so UI files dispatch polymorphically via
 * [MediaPlayerRegistry] instead of repeating `when { isKodi -> ...; isPlex -> ...; isJellyfin -> ... }`.
 */
interface MediaPlayerController {
    val supportedType: String
    val ecosystemLabel: String
    val supportsShuffle: Boolean get() = true
    val supportsSyncOffset: Boolean get() = false

    fun listSections(context: Context, device: TvStore.Tv): MediaLibraryResult<MediaLibrarySection>
    fun browseSection(context: Context, device: TvStore.Tv, sectionId: String): MediaLibraryResult<MediaLibraryItem>
    fun listChildren(context: Context, device: TvStore.Tv, container: MediaLibraryItem): MediaLibraryResult<MediaLibraryItem>
    fun searchLibrary(context: Context, device: TvStore.Tv, query: String): MediaLibraryResult<MediaLibraryItem>
    fun playItem(context: Context, device: TvStore.Tv, item: MediaLibraryItem): CommandResult

    fun getTracks(context: Context, device: TvStore.Tv): MediaTracksResult
    fun selectTrack(
        context: Context,
        device: TvStore.Tv,
        current: MediaTracksResult,
        kind: MediaTrackKind,
        trackId: String?,
    ): CommandResult

    fun seekTo(context: Context, device: TvStore.Tv, nowPlaying: MediaNowPlaying, positionMs: Long): CommandResult
    fun skipTrack(context: Context, device: TvStore.Tv, nowPlaying: MediaNowPlaying?, next: Boolean): CommandResult
    fun setRepeat(context: Context, device: TvStore.Tv, nowPlaying: MediaNowPlaying?, mode: MediaRepeatMode): CommandResult
    fun setShuffle(context: Context, device: TvStore.Tv, nowPlaying: MediaNowPlaying?, enabled: Boolean): CommandResult =
        CommandResult.Error("Shuffle is not supported on $ecosystemLabel")
}

object KodiMediaController : MediaPlayerController {
    override val supportedType: String = TvStore.TYPE_KODI
    override val ecosystemLabel: String = "Kodi"
    override val supportsSyncOffset: Boolean = true

    override fun listSections(context: Context, device: TvStore.Tv): MediaLibraryResult<MediaLibrarySection> =
        MediaLibraryResult(KodiClient(context, pinnedTarget = device).listLibrarySections())

    override fun browseSection(context: Context, device: TvStore.Tv, sectionId: String): MediaLibraryResult<MediaLibraryItem> =
        KodiClient(context, pinnedTarget = device).browseLibrarySection(sectionId, device.ip, device.clientKey)

    override fun listChildren(context: Context, device: TvStore.Tv, container: MediaLibraryItem): MediaLibraryResult<MediaLibraryItem> =
        KodiClient(context, pinnedTarget = device).listLibraryChildren(container, device.ip, device.clientKey)

    override fun searchLibrary(context: Context, device: TvStore.Tv, query: String): MediaLibraryResult<MediaLibraryItem> =
        KodiClient(context, pinnedTarget = device).searchLibrary(query, device.ip, device.clientKey)

    override fun playItem(context: Context, device: TvStore.Tv, item: MediaLibraryItem): CommandResult =
        KodiClient(context, pinnedTarget = device).playLibraryItem(item, device.ip, device.clientKey)

    override fun getTracks(context: Context, device: TvStore.Tv): MediaTracksResult =
        KodiClient(context, pinnedTarget = device).getTracks(device.ip, device.clientKey)

    override fun selectTrack(
        context: Context,
        device: TvStore.Tv,
        current: MediaTracksResult,
        kind: MediaTrackKind,
        trackId: String?,
    ): CommandResult {
        val kodi = KodiClient(context, pinnedTarget = device)
        return when (kind) {
            MediaTrackKind.SUBTITLE -> kodi.setSubtitleTrack(
                subtitleIndex = trackId?.toIntOrNull(),
                playerId = current.playerId,
                address = device.ip,
                creds = device.clientKey,
            )
            MediaTrackKind.AUDIO -> {
                val idx = trackId?.toIntOrNull() ?: return CommandResult.Error("Invalid audio track")
                kodi.setAudioTrack(idx, current.playerId, device.ip, device.clientKey)
            }
        }
    }

    override fun seekTo(context: Context, device: TvStore.Tv, nowPlaying: MediaNowPlaying, positionMs: Long): CommandResult =
        KodiClient(context, pinnedTarget = device).seekTo(positionMs, nowPlaying.playerId, device.ip, device.clientKey)

    override fun skipTrack(context: Context, device: TvStore.Tv, nowPlaying: MediaNowPlaying?, next: Boolean): CommandResult =
        KodiClient(context, pinnedTarget = device).skipTrack(next = next, address = device.ip, creds = device.clientKey)

    override fun setRepeat(context: Context, device: TvStore.Tv, nowPlaying: MediaNowPlaying?, mode: MediaRepeatMode): CommandResult {
        val kodiMode = when (mode) {
            MediaRepeatMode.ALL -> "all"
            MediaRepeatMode.ONE -> "one"
            MediaRepeatMode.OFF -> "off"
        }
        return KodiClient(context, pinnedTarget = device)
            .setRepeat(kodiMode, nowPlaying?.playerId ?: -1, device.ip, device.clientKey)
    }

    override fun setShuffle(context: Context, device: TvStore.Tv, nowPlaying: MediaNowPlaying?, enabled: Boolean): CommandResult =
        KodiClient(context, pinnedTarget = device)
            .setShuffle(enabled, nowPlaying?.playerId ?: -1, device.ip, device.clientKey)
}

object PlexMediaController : MediaPlayerController {
    override val supportedType: String = TvStore.TYPE_PLEX
    override val ecosystemLabel: String = "Plex"

    override fun listSections(context: Context, device: TvStore.Tv): MediaLibraryResult<MediaLibrarySection> =
        PlexClient(context, pinnedTarget = device).listLibrarySections(device.id)

    override fun browseSection(context: Context, device: TvStore.Tv, sectionId: String): MediaLibraryResult<MediaLibraryItem> =
        PlexClient(context, pinnedTarget = device).browseLibrarySection(device.id, sectionId)

    override fun listChildren(context: Context, device: TvStore.Tv, container: MediaLibraryItem): MediaLibraryResult<MediaLibraryItem> =
        PlexClient(context, pinnedTarget = device).listLibraryChildren(device.id, container)

    override fun searchLibrary(context: Context, device: TvStore.Tv, query: String): MediaLibraryResult<MediaLibraryItem> =
        PlexClient(context, pinnedTarget = device).searchLibrary(device.id, query)

    override fun playItem(context: Context, device: TvStore.Tv, item: MediaLibraryItem): CommandResult =
        PlexClient(context, pinnedTarget = device).playLibraryItem(device.id, item, device.ip, device.clientKey)

    override fun getTracks(context: Context, device: TvStore.Tv): MediaTracksResult =
        PlexClient(context, pinnedTarget = device).getTracks(device.id, device.ip, device.clientKey)

    override fun selectTrack(
        context: Context,
        device: TvStore.Tv,
        current: MediaTracksResult,
        kind: MediaTrackKind,
        trackId: String?,
    ): CommandResult {
        val plex = PlexClient(context, pinnedTarget = device)
        return when (kind) {
            MediaTrackKind.SUBTITLE -> plex.setSubtitleTrack(
                deviceId = device.id,
                streamId = trackId,
                partId = current.plexPartId,
                serverAddress = current.plexServerAddress,
                mediaType = current.mediaType,
                address = device.ip,
                targetId = device.clientKey,
            )
            MediaTrackKind.AUDIO -> {
                if (trackId == null) return CommandResult.Error("Invalid audio track")
                plex.setAudioTrack(
                    deviceId = device.id,
                    streamId = trackId,
                    partId = current.plexPartId,
                    serverAddress = current.plexServerAddress,
                    mediaType = current.mediaType,
                    address = device.ip,
                    targetId = device.clientKey,
                )
            }
        }
    }

    override fun seekTo(context: Context, device: TvStore.Tv, nowPlaying: MediaNowPlaying, positionMs: Long): CommandResult =
        PlexClient(context, pinnedTarget = device).seekTo(positionMs, nowPlaying.mediaType, device.ip, device.clientKey)

    override fun skipTrack(context: Context, device: TvStore.Tv, nowPlaying: MediaNowPlaying?, next: Boolean): CommandResult =
        PlexClient(context, pinnedTarget = device).sendPlayback(
            if (next) "skipNext" else "skipPrevious",
            device.ip,
            device.clientKey,
            nowPlaying?.mediaType ?: "video",
        )

    override fun setRepeat(context: Context, device: TvStore.Tv, nowPlaying: MediaNowPlaying?, mode: MediaRepeatMode): CommandResult {
        val plexModeVal = when (mode) {
            MediaRepeatMode.ALL -> 2
            MediaRepeatMode.ONE -> 1
            MediaRepeatMode.OFF -> 0
        }
        return PlexClient(context, pinnedTarget = device)
            .setRepeat(plexModeVal, nowPlaying?.mediaType ?: "video", device.ip, device.clientKey)
    }

    override fun setShuffle(context: Context, device: TvStore.Tv, nowPlaying: MediaNowPlaying?, enabled: Boolean): CommandResult =
        PlexClient(context, pinnedTarget = device)
            .setShuffle(enabled, nowPlaying?.mediaType ?: "video", device.ip, device.clientKey)
}

object JellyfinMediaController : MediaPlayerController {
    override val supportedType: String = TvStore.TYPE_JELLYFIN
    override val ecosystemLabel: String = "Jellyfin"
    override val supportsShuffle: Boolean = false

    override fun listSections(context: Context, device: TvStore.Tv): MediaLibraryResult<MediaLibrarySection> =
        JellyfinClient(context, pinnedTarget = device).listLibrarySections(device.ip, device.clientKey)

    override fun browseSection(context: Context, device: TvStore.Tv, sectionId: String): MediaLibraryResult<MediaLibraryItem> =
        JellyfinClient(context, pinnedTarget = device).browseLibrarySection(sectionId, device.ip, device.clientKey)

    override fun listChildren(context: Context, device: TvStore.Tv, container: MediaLibraryItem): MediaLibraryResult<MediaLibraryItem> =
        JellyfinClient(context, pinnedTarget = device).listLibraryChildren(container, device.ip, device.clientKey)

    override fun searchLibrary(context: Context, device: TvStore.Tv, query: String): MediaLibraryResult<MediaLibraryItem> =
        JellyfinClient(context, pinnedTarget = device).searchLibrary(query, device.ip, device.clientKey)

    override fun playItem(context: Context, device: TvStore.Tv, item: MediaLibraryItem): CommandResult =
        JellyfinClient(context, pinnedTarget = device).playLibraryItem(item, device.ip, device.clientKey)

    override fun getTracks(context: Context, device: TvStore.Tv): MediaTracksResult =
        JellyfinClient(context, pinnedTarget = device).getTracks(device.ip, device.clientKey)

    override fun selectTrack(
        context: Context,
        device: TvStore.Tv,
        current: MediaTracksResult,
        kind: MediaTrackKind,
        trackId: String?,
    ): CommandResult {
        val jf = JellyfinClient(context, pinnedTarget = device)
        return when (kind) {
            MediaTrackKind.SUBTITLE -> jf.setSubtitleTrack(
                streamIndex = trackId?.toIntOrNull(),
                address = device.ip,
                authRaw = device.clientKey,
            )
            MediaTrackKind.AUDIO -> {
                val idx = trackId?.toIntOrNull() ?: return CommandResult.Error("Invalid audio track")
                jf.setAudioTrack(idx, device.ip, device.clientKey)
            }
        }
    }

    override fun seekTo(context: Context, device: TvStore.Tv, nowPlaying: MediaNowPlaying, positionMs: Long): CommandResult =
        JellyfinClient(context, pinnedTarget = device).seekTo(positionMs, device.ip, device.clientKey)

    override fun skipTrack(context: Context, device: TvStore.Tv, nowPlaying: MediaNowPlaying?, next: Boolean): CommandResult =
        JellyfinClient(context, pinnedTarget = device).sendPlaystate(
            if (next) "NextTrack" else "PreviousTrack",
            device.ip,
            device.clientKey,
        )

    override fun setRepeat(context: Context, device: TvStore.Tv, nowPlaying: MediaNowPlaying?, mode: MediaRepeatMode): CommandResult {
        val jfMode = when (mode) {
            MediaRepeatMode.ALL -> "RepeatAll"
            MediaRepeatMode.ONE -> "RepeatOne"
            MediaRepeatMode.OFF -> "RepeatNone"
        }
        return JellyfinClient(context, pinnedTarget = device).setRepeatMode(jfMode, device.ip, device.clientKey)
    }
}

/** Registry resolving the [MediaPlayerController] for Kodi, Plex, or Jellyfin devices. */
object MediaPlayerRegistry {
    private val controllers: Map<String, MediaPlayerController> = listOf(
        KodiMediaController,
        PlexMediaController,
        JellyfinMediaController,
    ).associateBy { it.supportedType }

    fun forType(type: String?): MediaPlayerController? = type?.let { controllers[it] }
    fun forDevice(device: TvStore.Tv?): MediaPlayerController? = forType(device?.type)
}
