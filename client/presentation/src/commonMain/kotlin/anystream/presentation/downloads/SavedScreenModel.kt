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
import anystream.models.MetadataId
import anystream.presentation.core.ScreenModel

/** What is on this device, and what is on its way. */
data class SavedScreenModel(
    /** What isn't complete yet, also after a failure. Null until it is known. */
    val saving: List<SavedItem>? = null,
    /** What is on this device. The episodes of a show are one of them. */
    val titles: List<SavedTitle>? = null,
    /** In bytes. */
    val usedSpace: Long = 0,
    /** In bytes, 0 until it is known. */
    val freeSpace: Long = 0,
    val message: String? = null,
    val onMessageShown: () -> Unit = {},
    val onSettingsClicked: () -> Unit = {},
) : ScreenModel {
    val isEmpty: Boolean get() = saving?.isEmpty() == true && titles?.isEmpty() == true

    /** Like "12.0 GB used, 41.0 GB free". */
    val spaceText: String? get() = if (freeSpace > 0) "${formatBytes(usedSpace)} used, ${formatBytes(freeSpace)} free" else null

    val usedShare: Float get() = if (usedSpace + freeSpace > 0) (usedSpace.toDouble() / (usedSpace + freeSpace)).toFloat() else 0f
}

/** A movie, an episode, or an album, playlist or audiobook. */
data class SavedItem(
    /** The same while it changes. */
    val id: String,
    val name: String,
    /** The episode or who made it. */
    val detail: String?,
    /** How big it is or why it isn't there yet. */
    val status: String,
    val hasFailed: Boolean = false,
    /** How much is there, or else how much was watched. */
    val progress: Float? = null,
    val imageId: MetadataId? = null,
    val isSquare: Boolean = false,
    /** What the player gets for music and audiobooks, null for videos. */
    val audio: AudioDownloadItem? = null,
    /** Null while nothing of it can be played. */
    val onPlay: (() -> Unit)? = null,
    /** Goes on after a failure, or gets the file that the server has now. Null when there is no need. */
    val onRetry: (() -> Unit)? = null,
    val onRemove: () -> Unit = {},
) {
    /** For the buttons, which are read without the rest. */
    val label: String get() = listOfNotNull(name, detail.takeIf { audio == null }).joinToString(" · ")
}

data class SavedTitle(
    val id: String,
    val name: String,
    /** Like "4 episodes · 5.2 GB". */
    val detail: String,
    /** One, or the episodes of a show in their order. */
    val items: List<SavedItem>,
    val imageId: MetadataId? = null,
    val isSquare: Boolean = false,
    /** Whether the next episodes of the show are always on this device. */
    val isKept: Boolean = false,
    /** Removes all [items], and no longer keeps the show. */
    val onRemove: () -> Unit = {},
)

internal fun DownloadItem.toSavedItem(
    onPlay: () -> Unit,
    onRetry: () -> Unit,
    onRemove: () -> Unit,
): SavedItem {
    val title = record.title
    val isComplete = status == DownloadStatus.Complete
    return SavedItem(
        id = mediaLinkId.value,
        name = title.name,
        detail = title.episode?.label,
        status = statusText,
        hasFailed = status is DownloadStatus.Failed,
        progress = if (isComplete) position?.let { (it / record.info.runtime).toFloat().coerceIn(0f, 1f) } else progress,
        imageId = title.episode?.showId ?: title.mediaId,
        onPlay = onPlay.takeIf { canPlay },
        onRetry = onRetry.takeIf { canRetry },
        onRemove = onRemove,
    )
}

internal fun AudioDownloadItem.toSavedItem(
    onRetry: () -> Unit,
    onRemove: () -> Unit,
): SavedItem =
    SavedItem(
        id = "${key.kind} ${key.id}",
        name = download.name,
        detail = detail,
        status = statusText,
        hasFailed = status is DownloadStatus.Failed,
        progress = shownProgress,
        imageId = download.coverId,
        isSquare = true,
        audio = this,
        onRetry = onRetry.takeIf { canRetry },
        onRemove = onRemove,
    )

/** Of everything on this device, a file that several playlists have counts once. */
internal fun usedSpace(
    videos: List<DownloadItem>,
    audio: List<AudioDownloadItem>,
): Long =
    (videos + audio.flatMap(AudioDownloadItem::files).distinctBy { it.mediaLinkId }).sumOf { item ->
        val latest = when (item.status) {
            DownloadStatus.Complete -> item.size

            // The progress is that of the server, nothing is here yet.
            is DownloadStatus.Preparing -> 0L

            else -> (item.record.info.size * item.progress.toDouble()).toLong()
        }
        latest + (
            item.record.previous
                ?.info
                ?.size ?: 0L
        )
    }

/** How many titles there are, a show is one of them. */
internal fun countSavedTitles(
    videos: List<DownloadItem>,
    audio: List<AudioDownloadItem>,
): Int = videos.distinctBy { it.record.title.run { episode?.showId ?: mediaId } }.size + audio.size

internal fun episodesLabel(count: Int): String = if (count == 1) "1 episode" else "$count episodes"

/** Like "4 titles, 12.0 GB", null when there is nothing. */
internal fun savedSummary(
    videos: List<DownloadItem>,
    audio: List<AudioDownloadItem>,
): String? {
    val count = countSavedTitles(videos, audio)
    if (count == 0) return null
    return "${if (count == 1) "1 title" else "$count titles"}, ${formatBytes(usedSpace(videos, audio))}"
}

/** What happens when the user signs out, null when there is nothing on this device. */
fun signOutText(count: Int): String? =
    when (count) {
        0 -> null
        1 -> "The title saved on this device is removed."
        else -> "The $count titles saved on this device are removed."
    }
