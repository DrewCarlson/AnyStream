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

import anystream.client.downloads.DownloadItem
import anystream.client.downloads.DownloadStatus
import anystream.client.downloads.DownloadStatus.Failed
import anystream.client.downloads.DownloadStatus.Waiting
import anystream.client.downloads.DownloadTitle
import anystream.models.MediaItem
import anystream.models.MediaType
import anystream.models.VideoQuality
import anystream.models.api.DOWNLOAD_QUALITIES
import anystream.models.api.KEPT_EPISODES
import kotlin.math.roundToInt

/** Offers to save a title to this device. */
const val SAVE_LABEL = "Save to this device"

/** The button of a title that can be saved to this device or was. */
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

            DownloadStatus.Running -> shareOf(progress, record.info.size)

            is DownloadStatus.Preparing -> when {
                status.isRunning -> "Transcoding on the server · $percent%"
                else -> record.info.conversion?.problem ?: "Waiting for the server to transcode it"
            }

            is Waiting -> when (status.reason) {
                Waiting.Reason.QUEUE -> "Waiting · $size"
                Waiting.Reason.NETWORK -> "Waiting for a connection"
                Waiting.Reason.WIFI -> "Waiting for Wi-Fi"
                Waiting.Reason.SPACE -> "Waiting for free space"
            }

            is Failed -> when (status.reason) {
                Failed.Reason.REPLACED -> "The file on the server has changed. Save it again."
                Failed.Reason.MISSING -> "This file isn't available on the server right now."
                Failed.Reason.SPACE -> "There isn't enough free space on this device."
                Failed.Reason.CONVERSION -> "The server couldn't transcode it: ${record.info.conversion?.problem ?: "Unknown error"}"
                Failed.Reason.OTHER -> "Saving stopped at $percent%."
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
        DownloadStatus.Complete -> "Saved"
        DownloadStatus.Running -> "Saving $percent%"
        is DownloadStatus.Preparing -> "Preparing to save"
        is Waiting -> "Waiting to save"
        is Failed -> "Couldn't save"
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

/** Like "0.9 of 1.4 GB". */
internal fun shareOf(
    progress: Float,
    bytes: Long,
): String {
    val all = formatBytes(bytes)
    val done = bytes * progress.toDouble()
    val amount = when (all.substringAfter(' ')) {
        "TB" -> (done / 1e11).roundToInt().let { "${it / 10}.${it % 10}" }
        "GB" -> (done / 1e8).roundToInt().let { "${it / 10}.${it % 10}" }
        "MB" -> (done / 1e6).roundToInt().toString()
        else -> (done / 1e3).roundToInt().toString()
    }
    return "$amount of $all"
}

fun formatBytes(bytes: Long): String {
    val kilobytes = (bytes / 1e3).roundToInt()
    // Even the smallest file takes some space.
    if (kilobytes < 1000) return "${if (bytes > 0) kilobytes.coerceAtLeast(1) else 0} KB"
    val megabytes = (bytes / 1e6).roundToInt()
    if (megabytes < 1000) return "$megabytes MB"
    val tenths = (megabytes / 1e2).roundToInt()
    if (tenths < 10_000) return "${tenths / 10}.${tenths % 10} GB"
    val tenthsOfTerabytes = (bytes / 1e11).roundToInt()
    return "${tenthsOfTerabytes / 10}.${tenthsOfTerabytes % 10} TB"
}
