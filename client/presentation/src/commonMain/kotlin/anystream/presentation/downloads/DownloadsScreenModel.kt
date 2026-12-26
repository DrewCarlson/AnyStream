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
package anystream.presentation.downloads

import anystream.client.downloads.AudioDownloadItem
import anystream.client.downloads.DownloadItem
import anystream.client.downloads.DownloadStatus
import anystream.client.downloads.DownloadStatus.Failed
import anystream.client.downloads.DownloadStatus.Waiting
import anystream.client.downloads.DownloadTitle
import anystream.client.downloads.KeptShow
import anystream.models.MediaItem
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.VideoQuality
import anystream.models.api.DOWNLOAD_QUALITIES
import anystream.models.api.KEPT_EPISODES
import anystream.presentation.core.ScreenModel
import kotlin.math.roundToInt

data class DownloadsScreenModel(
    /** Null until they are known. */
    val items: List<DownloadItem>? = null,
    /** In bytes. */
    val freeSpace: Long = 0,
    val allowsMobileData: Boolean = false,
    val onSetAllowsMobileData: (Boolean) -> Unit = {},
    /** Of the next downloads, null for the original. */
    val quality: VideoQuality? = null,
    val onSetQuality: (VideoQuality?) -> Unit = {},
    val keptShows: List<KeptShow> = emptyList(),
    val onKeepEpisodes: (KeptShow, count: Int) -> Unit = { _, _ -> },
    val onPlay: (MediaLinkId) -> Unit = {},
    val onRemove: (DownloadItem) -> Unit = {},
    /** Continue after a failure, or get the file that the server has now. */
    val onRetry: (DownloadItem) -> Unit = {},
    val audio: List<AudioDownloadItem> = emptyList(),
    val onRemoveAudio: (AudioDownloadItem) -> Unit = {},
    val onRetryAudio: (AudioDownloadItem) -> Unit = {},
    val message: String? = null,
    val onMessageShown: () -> Unit = {},
) : ScreenModel

/** The button of a title that can be downloaded or was. */
data class DownloadActionModel(
    val label: String,
    /** Whether [label] tells how far it is, instead of offering it. */
    val isStarted: Boolean,
    val isComplete: Boolean,
    val onClick: () -> Unit,
)

/** The next episodes of a show that are always on the device. */
data class KeepEpisodesModel(
    /** 0 when there are none. */
    val count: Int,
    val onSelect: (count: Int) -> Unit,
)

val downloadQualityOptions: List<Pair<VideoQuality?, String>> =
    listOf(null to "Original") + DOWNLOAD_QUALITIES.map { it to it.label }

/** @param count of a show, which an earlier version can have offered. */
fun keepEpisodesOptions(count: Int): List<Pair<Int, String>> =
    (KEPT_EPISODES + 0 + count).distinct().sorted().map { it to keepEpisodesLabel(it) }

fun keepEpisodesLabel(count: Int): String =
    when (count) {
        0 -> "Off"
        1 -> "Next episode"
        else -> "Next $count episodes"
    }

val DownloadTitle.label: String get() = listOfNotNull(name, episode?.label).joinToString(" · ")

val DownloadItem.percent: Int get() = (progress * 100).toInt()

val DownloadItem.statusText: String
    get() {
        val size = formatBytes(if (status == DownloadStatus.Complete) this.size else record.info.size)
        return when (val status = status) {
            DownloadStatus.Complete -> if (record.isOutdated) "$size · Newer version available" else size

            DownloadStatus.Running -> "Downloading · $percent% of $size"

            is DownloadStatus.Preparing -> when {
                status.isRunning -> "Transcoding on the server · $percent%"
                else -> record.info.conversion?.problem ?: "Waiting for the server to transcode it"
            }

            is Waiting -> when (status.reason) {
                Waiting.Reason.QUEUE -> "Waiting to download · $size"
                Waiting.Reason.NETWORK -> "Waiting for a connection · $percent% of $size"
                Waiting.Reason.WIFI -> "Waiting for Wi-Fi · $percent% of $size"
                Waiting.Reason.SPACE -> "Waiting for free space · $percent% of $size"
            }

            is Failed -> when (status.reason) {
                Failed.Reason.REPLACED -> "The file on the server has changed. Download it again."
                Failed.Reason.MISSING -> "This file isn't available on the server right now."
                Failed.Reason.SPACE -> "There isn't enough free space on this device."
                Failed.Reason.CONVERSION -> "The server couldn't transcode it: ${record.info.conversion?.problem ?: "Unknown error"}"
                Failed.Reason.OTHER -> "The download was interrupted at $percent%."
            }
        }
    }

val DownloadItem.canRetry: Boolean get() = status is Failed || record.isOutdated

internal val DownloadItem.actionLabel: String get() = actionLabel(status, percent)

internal fun actionLabel(
    status: DownloadStatus,
    percent: Int,
): String =
    when (status) {
        DownloadStatus.Complete -> "Downloaded"
        DownloadStatus.Running -> "Downloading $percent%"
        is DownloadStatus.Preparing -> "Preparing download"
        is Waiting -> "Waiting to download"
        is Failed -> "Download failed"
    }

/** What the player shows without the server. */
fun DownloadTitle.toMediaItem(): MediaItem =
    MediaItem(
        mediaId = mediaId,
        contentTitle = name,
        subtitle1 = episode?.label,
        overview = "",
        releaseDate = null,
        mediaLinks = emptyList(),
        wide = episode != null,
        rootMetadataId = episode?.showId,
        mediaType = if (episode == null) MediaType.MOVIE else MediaType.TV_EPISODE,
    )

fun formatBytes(bytes: Long): String {
    val kilobytes = (bytes / 1e3).roundToInt()
    // Even the smallest file takes some space.
    if (kilobytes < 1000) return "${if (bytes > 0) kilobytes.coerceAtLeast(1) else 0} KB"
    val megabytes = (bytes / 1e6).roundToInt()
    if (megabytes < 1000) return "$megabytes MB"
    val tenths = (megabytes / 1e2).roundToInt()
    return "${tenths / 10}.${tenths % 10} GB"
}
