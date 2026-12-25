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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.downloads.AudioDownload
import anystream.client.downloads.AudioDownloadItem
import anystream.client.downloads.DownloadStatus
import anystream.client.downloads.DownloadStatus.Failed
import anystream.client.downloads.DownloadStatus.Waiting
import anystream.client.downloads.Downloads

/** Downloads an album, playlist or audiobook, and then leads to it. */
data class AudioDownloadModel(
    val action: DownloadActionModel,
    /** Something that failed. */
    val message: String? = null,
    val onMessageShown: () -> Unit = {},
)

/** @return null where nothing can be downloaded, and while [download] isn't known. */
@Composable
internal fun produceAudioDownload(
    downloads: Downloads?,
    download: AudioDownload?,
    onOpenDownloads: () -> Unit,
): AudioDownloadModel? {
    if (downloads == null || download == null) return null
    val scope = rememberCoroutineScope()
    val items by downloads.audio.collectAsState()
    var message by remember { mutableStateOf<String?>(null) }
    val item = items?.find { it.key == download.key }
    if (item == null && download.mediaLinkIds.isEmpty()) return null
    return AudioDownloadModel(
        action = DownloadActionModel(
            label = item?.run { actionLabel(status, percent) } ?: "Download",
            isStarted = item != null,
            isComplete = item?.status == DownloadStatus.Complete,
            onClick = {
                if (item == null) scope.launchDownloadTask({ message = it }) { downloads.startAudio(download) } else onOpenDownloads()
            },
        ),
        message = message,
        onMessageShown = { message = null },
    )
}

val AudioDownloadItem.percent: Int get() = (progress * 100).toInt()

/** Below the name. */
val AudioDownloadItem.detail: String?
    get() = if (key.kind == AudioDownload.Kind.PLAYLIST) "Playlist" else download.artist

val AudioDownloadItem.canPlay: Boolean get() = completeCount > 0

val AudioDownloadItem.canRetry: Boolean get() = status is Failed || isOutdated

/** Where the user is in a book on the device, else how much of it is there. */
val AudioDownloadItem.shownProgress: Float?
    get() {
        val book = download.book?.book
        val position = book?.progress?.takeUnless { it.isFinished }?.position
        return when {
            status != DownloadStatus.Complete -> progress
            book == null || position == null || !book.duration.isPositive() -> null
            else -> (position / book.duration).toFloat().coerceIn(0f, 1f)
        }
    }

val AudioDownloadItem.statusText: String
    get() {
        val files = "$completeCount of $fileCount files"
        return when (val status = status) {
            DownloadStatus.Complete -> formatBytes(size) + if (isOutdated) " · Newer version available" else ""

            DownloadStatus.Running -> "Downloading · $files"

            is DownloadStatus.Preparing -> "Waiting for the server · $files"

            is Waiting -> when (status.reason) {
                Waiting.Reason.QUEUE -> "Waiting to download · $files"
                Waiting.Reason.NETWORK -> "Waiting for a connection · $files"
                Waiting.Reason.WIFI -> "Waiting for Wi-Fi · $files"
                Waiting.Reason.SPACE -> "Waiting for free space · $files"
            }

            is Failed -> when (status.reason) {
                Failed.Reason.REPLACED -> "The files on the server have changed. Download them again."
                Failed.Reason.MISSING -> "Some files aren't available on the server right now · $files"
                Failed.Reason.SPACE -> "There isn't enough free space on this device · $files"
                Failed.Reason.CONVERSION, Failed.Reason.OTHER -> "Some files couldn't be downloaded · $files"
            }
        }
    }
