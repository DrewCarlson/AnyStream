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
import anystream.models.MediaLinkId
import anystream.models.PlaybackSource
import anystream.models.PlaybackState
import anystream.models.TrackChoice
import anystream.models.UserId
import kotlinx.serialization.Serializable
import kotlin.time.Duration
import kotlin.time.Instant

/** How many [DownloadChecksRequest.mediaLinkIds] or [PlaybackProgressRequest.entries] one request can have. */
const val MAX_DOWNLOAD_ITEMS = 200

/**
 * Asks how to download a file.
 *
 * @param userId who will own the download. The server answers nobody else, as another user can have
 * signed in on the device in the meantime.
 */
@Serializable
data class DownloadInfoRequest(
    val userId: UserId,
    val capabilities: ClientCapabilities,
)

/** What a player needs to play the original file without a connection. */
@Serializable
data class DownloadInfo(
    /** Changes when the file is replaced. */
    val version: String,
    /** In bytes. */
    val size: Long,
    val runtime: Duration,
    /** Like for direct play. Its urls need the header of a session, and don't expire. */
    val source: PlaybackSource,
)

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
 * @param version of the file that [tracks] belong to, see [DownloadInfo.version].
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
    /** See [DownloadInfo.version], null when there is no such file at the moment. */
    val version: String? = null,
    /** Null when it wasn't started, or was watched to the end. */
    val playbackState: PlaybackState? = null,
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
