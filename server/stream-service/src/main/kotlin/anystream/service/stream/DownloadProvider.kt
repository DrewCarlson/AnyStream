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
import anystream.models.ContentAccess
import anystream.models.Descriptor
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaMarker
import anystream.models.Permission
import anystream.models.SubtitleCues
import anystream.models.SubtitleTrack
import anystream.models.TrackChoice
import anystream.models.UserId
import anystream.models.VideoLimit
import anystream.models.VideoQuality
import anystream.models.api.DownloadCheck
import anystream.models.api.DownloadExtras
import anystream.models.isDisc
import anystream.service.stream.encoding.AudioOutput
import anystream.service.stream.encoding.SessionQualities
import anystream.service.stream.encoding.holds
import anystream.service.stream.encoding.usefulBitrate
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
import kotlin.time.DurationUnit.SECONDS

/** What a device gets that can't play the original, unless the user wants less. */
private val DEFAULT_QUALITY = VideoQuality(1080, 8_000_000)

/** Clients ask again until all of a large file was read. */
private val SUBTITLE_TIMEOUT = 5.seconds

/** An original file with what a player needs to know about it. */
class DownloadableFile internal constructor(
    val file: OriginalFile,
    val size: Long,
    /** Whether the device can play it as it is. */
    val isPlayable: Boolean,
    /** What to convert the video to, null when the original is wanted or the user may not convert it. */
    val conversion: Conversion?,
    val info: MediaInfo,
    val subtitles: List<SubtitleTrack>,
    /** The [SubtitleTrack.id] that the user wants to see. */
    val subtitle: String?,
    val markers: List<MediaMarker>,
    /** See [DownloadExtras.revision], without what isn't known here. */
    val extras: String,
) {
    /** @param estimatedSize in bytes. */
    class Conversion internal constructor(
        val quality: VideoQuality,
        val estimatedSize: Long,
    )
}

/** Files that users keep on their devices. */
@SingleIn(ServerScope::class)
@Inject
class DownloadProvider(
    private val queries: StreamServiceQueries,
    private val streamService: StreamService,
    private val mediaFileProbe: MediaFileProbe,
    private val subtitleExtractor: SubtitleExtractor,
    private val fs: FileSystem,
) {
    /**
     * Null when the user can't see the file, or when it can't be read.
     *
     * @param quality the most that the user wants, null for the original.
     */
    suspend fun describe(
        mediaLinkId: MediaLinkId,
        userId: UserId,
        permissions: Set<Permission>,
        capabilities: ClientCapabilities,
        quality: VideoQuality? = null,
    ): DownloadableFile? {
        val access = queries.fetchAccess(userId, permissions)
        val mediaLink = queries.fetchMediaLink(mediaLinkId, access) ?: return null
        val metadataId = mediaLink.metadataId ?: return null
        val path = mediaLink.filePath?.run(fs::getPath) ?: return null
        val titleId = mediaLink.rootMetadataId ?: metadataId
        val preferences = queries.fetchTrackPreferences(userId)
        val wishes = TrackWishes(
            mediaLinkId = mediaLinkId,
            choice = TrackChoice(),
            remembered = queries.fetchTitleTracks(userId, titleId),
            preferences = preferences,
            originalLanguage = queries.fetchOriginalLanguage(titleId, preferences),
        )
        val info = try {
            mediaFileProbe.probeFile(path, wishes::chooseAudio)
        } catch (_: DiscException) {
            null
        } ?: return null
        val file = openFile(path, info.container.orEmpty()) ?: return null
        // Before the rest, so that a change in between is noticed the next time.
        val extras = findRevision(mediaLink, file.first.version, access)
        val subtitles = info.subtitleTracks + streamService.findSubtitleFiles(mediaLink, path, access).keys
        val subtitle = wishes.chooseSubtitle(
            // Nothing can draw images into the video later.
            tracks = subtitles.filterNot(SubtitleTrack::isImage),
            audio = info.audioTracks.find { it.index == info.audio?.position },
            isVideoEncoded = false,
        )
        val isDisc = mediaLink.isDisc
        val isPlayable = !isDisc && info.container != null && choosePlayback(info, capabilities).isDirect
        // The limit outside the home is for streams, a download may take longer than the video.
        val limits = queries.fetchLimits(userId, isAtHome = true)
        return DownloadableFile(
            file = file.first,
            size = file.second,
            isPlayable = isPlayable,
            conversion = if (isDisc) null else chooseConversion(info, file.second, quality, isPlayable, limits),
            info = info,
            subtitles = subtitles,
            subtitle = subtitle?.id,
            markers = createMarkers(info.chapters, info.runtime, streamService.findDetectedMarkers(mediaLinkId, path)),
            extras = extras,
        )
    }

    /** Without the pictures for seeking. Null when the user can't see the file, or when it can't be read. */
    suspend fun findExtras(
        mediaLinkId: MediaLinkId,
        userId: UserId,
        permissions: Set<Permission>,
    ): DownloadExtras? {
        val access = queries.fetchAccess(userId, permissions)
        val mediaLink = queries.fetchMediaLink(mediaLinkId, access)?.takeIf { it.metadataId != null } ?: return null
        val path = mediaLink.findPath() ?: return null
        val version = openFile(path, container = "")?.first?.version ?: return null
        val info = mediaFileProbe.probeFile(path) ?: return null
        return DownloadExtras(
            version = version,
            revision = findRevision(mediaLink, version, access),
            markers = createMarkers(info.chapters, info.runtime, queries.fetchDetectedMarkers(mediaLinkId, version)),
            subtitleTracks = info.subtitleTracks + streamService.findSubtitleFiles(mediaLink, path, access).keys,
        )
    }

    private suspend fun findRevision(
        mediaLink: MediaLink,
        version: String,
        access: ContentAccess,
    ): String = findRevisions(listOf(mediaLink), mapOf(mediaLink.id to version), access).getValue(mediaLink.id)

    /**
     * Cheap enough for all files of a device, so it doesn't read them.
     *
     * @param versions of all [mediaLinks].
     */
    private suspend fun findRevisions(
        mediaLinks: List<MediaLink>,
        versions: Map<MediaLinkId, String>,
        access: ContentAccess,
    ): Map<MediaLinkId, String> {
        val videos = mediaLinks.filter { it.descriptor == Descriptor.VIDEO }
        val videoIds = videos.map { it.id }.toSet()
        val markers = queries.fetchDetectedMarkers(versions.filterKeys { it in videoIds })
        val files = queries.fetchAllRelatedFiles(videos, access)
        val downloaded = queries.fetchDownloadedSubtitles(videoIds)
        return mediaLinks.map { it.id }.associateWith { id ->
            if (id in videoIds) {
                createRevision(markers[id].orEmpty(), files[id].orEmpty(), downloaded[id].orEmpty().keys)
            } else {
                ""
            }
        }
    }

    private fun createRevision(
        markers: List<MediaMarker>,
        files: List<MediaLink>,
        downloadedSubtitles: Set<SubtitleTrack>,
    ): String {
        val found = markers.map { "${it.type.name} ${it.start.inWholeMilliseconds}-${it.end.inWholeMilliseconds}" }
        val subtitles = files.filter { it.descriptor == Descriptor.SUBTITLE }.map { it.id.value } + downloadedSubtitles.map { it.id }
        return (found.sorted() + subtitles.sorted())
            .joinToString()
            .hashCode()
            .toUInt()
            .toString(16)
    }

    private fun chooseConversion(
        info: MediaInfo,
        size: Long,
        wanted: VideoQuality?,
        isPlayable: Boolean,
        limits: StreamLimits,
    ): DownloadableFile.Conversion? {
        val video = info.video ?: return null
        if (!limits.allowsEncoding) return null
        if (wanted == null && isPlayable) return null
        // Video that every device shows is only repackaged, if it needs no more than this.
        val isCommon = video.codec == "h264" && DEFAULT_QUALITY.holds(video)
        val bitrate = info.bitrate?.toInt()
        val most = wanted ?: DEFAULT_QUALITY.copy(bitrate = maxOf(DEFAULT_QUALITY.bitrate, bitrate?.takeIf { isCommon } ?: 0))
        val reduced = SessionQualities(info, most, limits.maxBitrate).current
        if (reduced == null && isPlayable) return null
        val quality = reduced ?: most.copy(bitrate = minOf(most.bitrate, limits.maxBitrate ?: Int.MAX_VALUE))
        val estimatedSize = if (isCommon && bitrate != null && bitrate <= quality.bitrate) {
            size
        } else {
            val videoBitrate = minOf(quality.bitrate, usefulBitrate(video, VideoLimit(quality.width, quality.height, frameRate = 60)))
            ((videoBitrate + info.audioTracks.size * AudioOutput().bitrate) / 8.0 * info.runtime.toDouble(SECONDS)).toLong()
        }
        return DownloadableFile.Conversion(quality, estimatedSize)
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
        val versions = withContext(IO) {
            links.values
                .mapNotNull { link ->
                    link.filePath?.let { path -> runCatching { link.id to fs.getPath(path).fileVersion() }.getOrNull() }
                }.toMap()
        }
        val revisions = findRevisions(links.values.filter { it.id in versions }, versions, access)
        return mediaLinkIds.map { id ->
            DownloadCheck(
                mediaLinkId = id,
                // Nothing tells the rating or library of a file that is gone.
                isAllowed = id in links || !access.isLimited,
                version = versions[id],
                playbackState = positions[id].takeIf { id in links },
                extras = revisions[id],
            )
        }
    }
}
