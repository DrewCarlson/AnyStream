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
package anystream.models.api

import anystream.models.ClientCapabilities
import anystream.models.Episode
import anystream.models.MediaLinkId
import anystream.models.MediaMarker
import anystream.models.MediaMarkersSerializer
import anystream.models.PlaybackSource
import anystream.models.PlaybackState
import anystream.models.SubtitleTrack
import anystream.models.TrackChoice
import anystream.models.TvShow
import anystream.models.UserId
import anystream.models.VideoQuality
import kotlinx.serialization.Serializable
import kotlin.time.Duration
import kotlin.time.Instant

/** How many [DownloadChecksRequest.mediaLinkIds] or [PlaybackProgressRequest.entries] one request can have. */
const val MAX_DOWNLOAD_ITEMS = 200

/** What can be chosen instead of the original, best first. */
val DOWNLOAD_QUALITIES = listOf(
    VideoQuality(1080, 8_000_000),
    VideoQuality(720, 3_000_000),
    VideoQuality(480, 1_500_000),
)

/** How many episodes of a show can be kept on a device. */
val KEPT_EPISODES = listOf(1, 3, 5, 10)

/**
 * Asks how to download a file.
 *
 * @param userId who will own the download. The server answers nobody else, as another user can have
 * signed in on the device in the meantime.
 * @param quality the most that the user wants, null for the original.
 * @param order made up by the device for one download, so that asking again doesn't convert the file twice. Without
 * one, only originals can be downloaded.
 */
@Serializable
data class DownloadInfoRequest(
    val userId: UserId,
    val capabilities: ClientCapabilities,
    val quality: VideoQuality? = null,
    val order: String? = null,
)

/** What a player needs to play a file without a connection. */
@Serializable
data class DownloadInfo(
    /** Of the file to download. Changes when it is replaced, and is never used for another one. */
    val version: String,
    /** In bytes, an estimate until the file is converted. */
    val size: Long,
    val runtime: Duration,
    /** Like for direct play. Its urls need the header of a session, and don't expire. */
    val source: PlaybackSource,
    /** The [version] of the original, null when the original itself is downloaded. */
    val convertedFrom: String? = null,
    /** Null when the original is downloaded. */
    val conversion: DownloadConversion? = null,
    /** The [DownloadExtras.revision] of what is in [source], null for older servers. */
    val extras: String? = null,
) {
    /** Of the original, which tells whether the download is outdated. */
    val originalVersion: String get() = convertedFrom ?: version
}

/** What a player uses besides the file, as the server can still find or create it after the download. */
@Serializable
data class DownloadExtras(
    /** See [DownloadInfo.originalVersion]. */
    val version: String,
    /** Changes with the rest, see [DownloadCheck.extras]. */
    val revision: String,
    @Serializable(with = MediaMarkersSerializer::class)
    val markers: List<MediaMarker> = emptyList(),
    val subtitleTracks: List<SubtitleTrack> = emptyList(),
    /** See [PlaybackSource.previewsUrl]. */
    val previewsUrl: String? = null,
)

/** A file that the server converts for one download, and deletes afterwards. */
@Serializable
data class DownloadConversion(
    val state: State,
    /** From 0 to 1. */
    val progress: Float = 0f,
    /** In bytes, once it is [State.READY]. */
    val size: Long? = null,
    /** Why it [State.FAILED], or why it has to wait. */
    val problem: String? = null,
) {
    enum class State { QUEUED, RUNNING, READY, FAILED }
}

/** What a device should have of a show for the next time without a connection. */
@Serializable
data class NextDownloads(
    val show: TvShow,
    /** Those that come after the last one that was watched. */
    val files: List<File>,
    /** All files of the show whose episodes were watched. */
    val watched: Set<MediaLinkId> = emptySet(),
) {
    /** @param episodes all in the file, in their order. */
    @Serializable
    data class File(
        val mediaLinkId: MediaLinkId,
        val episodes: List<Episode>,
    )
}

/** @param userId the owner of the downloads, see [DownloadInfoRequest.userId]. */
@Serializable
data class DownloadChecksRequest(
    val userId: UserId,
    val mediaLinkIds: List<MediaLinkId>,
)

/**
 * What the user chose in the player of a download, so that other files of the title start with it as well.
 *
 * @param userId the owner of the download, see [DownloadInfoRequest.userId].
 * @param version of the original that [tracks] belong to, see [DownloadInfo.originalVersion].
 */
@Serializable
data class DownloadTracksRequest(
    val userId: UserId,
    val version: String,
    val tracks: TrackChoice,
)

/** What the server knows about a file that was downloaded. */
@Serializable
data class DownloadCheck(
    val mediaLinkId: MediaLinkId,
    /** False when the user may no longer see it. A download of a file that is gone can be kept by users without limits. */
    val isAllowed: Boolean,
    /** See [DownloadInfo.originalVersion], null when there is no such file at the moment. */
    val version: String? = null,
    /** Null when it wasn't started, or was watched to the end. */
    val playbackState: PlaybackState? = null,
    /** The [DownloadExtras.revision] at the moment. Null without a [version], and for older servers. */
    val extras: String? = null,
)

/**
 * Something that was played without the server, which can still grow. It is identified by its user, [mediaLinkId] and
 * [startedAt]. Sending it again changes nothing unless [updatedAt] is later.
 */
@Serializable
data class PlaybackProgress(
    val mediaLinkId: MediaLinkId,
    val startedAt: Instant,
    /** When the player was at [position]. */
    val updatedAt: Instant,
    val position: Duration,
    val runtime: Duration,
    /** How long it was playing, without pauses and what was skipped. */
    val watched: Duration,
)

/** @param userId who played it, see [DownloadInfoRequest.userId]. */
@Serializable
data class PlaybackProgressRequest(
    val userId: UserId,
    /** By the clock of the device like all times here, which tells the server how wrong it is. */
    val sentAt: Instant,
    val entries: List<PlaybackProgress>,
)
