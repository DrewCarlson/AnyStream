/*
 * AnyStream
 * Copyright (C) 2026 AnyStream Maintainers
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package anystream.service.stream

import anystream.di.ServerScope
import anystream.disc.DiscException
import anystream.models.ClientCapabilities
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaMarker
import anystream.models.Permission
import anystream.models.SubtitleCues
import anystream.models.SubtitleTrack
import anystream.models.TrackChoice
import anystream.models.UserId
import anystream.models.api.DownloadCheck
import anystream.models.isDisc
import anystream.service.stream.markers.createMarkers
import anystream.service.stream.subtitle.SubtitleExtractor
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.FileSystem
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

/** Clients ask again until all of a large file was read. */
private val SUBTITLE_TIMEOUT = 5.seconds

/** An original file with what a player needs to know about it. */
class DownloadableFile internal constructor(
    val file: OriginalFile,
    val size: Long,
    /** Whether the device can play it as it is. */
    val isPlayable: Boolean,
    val info: MediaInfo,
    val subtitles: List<SubtitleTrack>,
    /** The [SubtitleTrack.id] that the user wants to see. */
    val subtitle: String?,
    val markers: List<MediaMarker>,
)

/** Original files that users keep on their devices. */
@SingleIn(ServerScope::class)
@Inject
class DownloadProvider(
    private val queries: StreamServiceQueries,
    private val streamService: StreamService,
    private val mediaFileProbe: MediaFileProbe,
    private val subtitleExtractor: SubtitleExtractor,
    private val fs: FileSystem,
) {
    /** Null when the user can't see the file, or when it can't be read. */
    suspend fun describe(
        mediaLinkId: MediaLinkId,
        userId: UserId,
        permissions: Set<Permission>,
        capabilities: ClientCapabilities,
    ): DownloadableFile? {
        val access = queries.fetchAccess(userId, permissions)
        val mediaLink = queries.fetchMediaLink(mediaLinkId, access) ?: return null
        val metadataId = mediaLink.metadataId ?: return null
        val path = mediaLink.filePath?.run(fs::getPath) ?: return null
        val wishes = TrackWishes(
            mediaLinkId = mediaLinkId,
            choice = TrackChoice(),
            remembered = queries.fetchTitleTracks(userId, mediaLink.rootMetadataId ?: metadataId),
            preferences = queries.fetchTrackPreferences(userId),
        )
        val info = try {
            mediaFileProbe.probeFile(path, wishes::chooseAudio)
        } catch (_: DiscException) {
            null
        } ?: return null
        val file = openFile(path, info.container.orEmpty()) ?: return null
        val subtitles = info.subtitleTracks + streamService.findSubtitleFiles(mediaLink, path, access).keys
        val subtitle = wishes.chooseSubtitle(
            // Nothing can draw images into the video later.
            tracks = subtitles.filterNot(SubtitleTrack::isImage),
            audio = info.audioTracks.find { it.index == info.audio?.position },
            isVideoEncoded = false,
        )
        return DownloadableFile(
            file = file.first,
            size = file.second,
            isPlayable = info.container != null && choosePlayback(info, capabilities).isDirect,
            info = info,
            subtitles = subtitles,
            subtitle = subtitle?.id,
            markers = createMarkers(info.chapters, info.runtime, streamService.findDetectedMarkers(mediaLinkId, path)),
        )
    }

    /** Null when the user can't see the file, or when it can't be read. */
    suspend fun findFile(
        mediaLinkId: MediaLinkId,
        userId: UserId,
        permissions: Set<Permission>,
    ): OriginalFile? {
        val mediaLink = queries.fetchMediaLink(mediaLinkId, queries.fetchAccess(userId, permissions))
        return mediaLink
            ?.findPath()
            ?.let { openFile(it, container = "") }
            ?.first
    }

    suspend fun isAllowed(
        mediaLinkId: MediaLinkId,
        userId: UserId,
        permissions: Set<Permission>,
    ): Boolean = queries.fetchMediaLink(mediaLinkId, queries.fetchAccess(userId, permissions)) != null

    /** Null for the folder of a disc, which only the server can play. */
    private fun MediaLink.findPath(): Path? = filePath?.takeUnless { isDisc }?.run(fs::getPath)

    private suspend fun openFile(
        path: Path,
        container: String,
    ): Pair<OriginalFile, Long>? =
        try {
            withContext(IO) { OriginalFile(path, container) to path.toFile().length() }
        } catch (_: IOException) {
            null
        }

    sealed interface Subtitles {
        /** It will be ready later. */
        data object Loading : Subtitles

        class Ready(
            val cues: SubtitleCues,
        ) : Subtitles
    }

    /** All of a text subtitle, null when there is no such text. */
    suspend fun findSubtitles(
        mediaLinkId: MediaLinkId,
        userId: UserId,
        permissions: Set<Permission>,
        trackId: String,
    ): Subtitles? {
        val access = queries.fetchAccess(userId, permissions)
        val mediaLink = queries.fetchMediaLink(mediaLinkId, access)?.takeIf { it.metadataId != null } ?: return null
        val path = mediaLink.findPath() ?: return null
        val info = mediaFileProbe.probeFile(path) ?: return null
        val embedded = info.subtitleTracks.find { it.id == trackId }
        if (embedded == null) {
            val files = streamService.findSubtitleFiles(mediaLink, path, access)
            val (track, file) = files.entries.find { (track) -> track.id == trackId } ?: return null
            return Subtitles.Ready(SubtitleCues(subtitleExtractor.readExternal(file, track.language, info.video?.frameRate)))
        }
        if (embedded.isImage) return null
        if (!subtitleExtractor.extract(path, info.subtitleTracks, SUBTITLE_TIMEOUT)) return Subtitles.Loading
        return Subtitles.Ready(SubtitleCues(subtitleExtractor.readEmbedded(path, embedded, info.subtitleTracks, info.start)))
    }

    /**
     * Look for the tracks that were chosen in a download when the user plays another file of the title.
     *
     * @return false when the user can't see the file, or when it isn't the one with this [version] anymore.
     */
    suspend fun rememberTracks(
        mediaLinkId: MediaLinkId,
        userId: UserId,
        permissions: Set<Permission>,
        version: String,
        choice: TrackChoice,
    ): Boolean {
        val access = queries.fetchAccess(userId, permissions)
        val mediaLink = queries.fetchMediaLink(mediaLinkId, access) ?: return false
        val metadataId = mediaLink.metadataId ?: return false
        val path = mediaLink.findPath() ?: return false
        if (openFile(path, container = "")?.first?.version != version) return false
        val info = mediaFileProbe.probeFile(path) ?: return false
        val subtitles = info.subtitleTracks + streamService.findSubtitleFiles(mediaLink, path, access).keys
        streamService.rememberTracks(
            userId = userId,
            titleId = mediaLink.rootMetadataId ?: metadataId,
            mediaLinkId = mediaLinkId,
            tracks = SessionTracks(info.audioTracks, subtitles, subtitle = null, subtitleFiles = emptyMap()),
            choice = choice,
        )
        return true
    }

    /** What the device has to know about files that the user has downloaded before. */
    suspend fun check(
        userId: UserId,
        permissions: Set<Permission>,
        mediaLinkIds: List<MediaLinkId>,
    ): List<DownloadCheck> {
        val access = queries.fetchAccess(userId, permissions)
        val links = queries.fetchMediaLinksById(mediaLinkIds, access).associateBy { it.id }
        val positions = queries.fetchPlaybackStates(userId, mediaLinkIds).associateBy { it.mediaLinkId }
        return withContext(IO) {
            mediaLinkIds.map { id ->
                val link = links[id]
                DownloadCheck(
                    mediaLinkId = id,
                    // Nothing tells the rating or library of a file that is gone.
                    isAllowed = link != null || !access.isLimited,
                    version = link?.filePath?.let { runCatching { fs.getPath(it).fileVersion() }.getOrNull() },
                    playbackState = positions[id].takeIf { link != null },
                )
            }
        }
    }
}
