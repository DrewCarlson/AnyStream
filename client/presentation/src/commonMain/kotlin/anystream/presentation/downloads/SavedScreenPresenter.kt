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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.downloads.AudioDownloadItem
import anystream.client.downloads.DownloadItem
import anystream.client.downloads.DownloadStatus
import anystream.client.downloads.Downloads
import anystream.models.MediaLinkId
import anystream.presentation.core.Presenter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.seconds

private val FREE_SPACE_INTERVAL = 2.seconds

data class SavedScreenProps(
    val onPlay: (MediaLinkId) -> Unit,
    /** Leads to the settings for what is saved on this device. */
    val onSettingsClicked: () -> Unit = {},
)

/** @param downloads null when nothing can be saved on this platform, nothing leads to the screen then. */
@SingleIn(AppScope::class)
@Inject
class SavedScreenPresenter(
    private val downloads: Downloads? = null,
) : Presenter<SavedScreenProps, SavedScreenModel> {
    @Composable
    override fun model(props: SavedScreenProps): SavedScreenModel {
        val downloads = downloads ?: return SavedScreenModel(saving = emptyList(), titles = emptyList())
        val scope = rememberCoroutineScope()
        val videos by downloads.items.collectAsState()
        val audio by downloads.audio.collectAsState()
        val keptShows by remember { downloads.keptShows }.collectAsState(emptyList())
        val freeSpace by produceState(0L) {
            // Files are deleted in the background, and other apps need space as well.
            while (true) {
                value = downloads.freeSpace()
                delay(FREE_SPACE_INTERVAL)
            }
        }
        var message by remember { mutableStateOf<String?>(null) }

        fun perform(task: suspend () -> Unit) {
            scope.launchDownloadTask({ message = it }, task)
        }

        fun DownloadItem.toItem() =
            toSavedItem(
                onPlay = { props.onPlay(mediaLinkId) },
                onRetry = { perform { downloads.retry(mediaLinkId) } },
                onRemove = { perform { downloads.remove(mediaLinkId) } },
            )

        fun AudioDownloadItem.toItem() =
            toSavedItem(onRetry = { perform { downloads.retryAudio(key) } }, onRemove = { perform { downloads.removeAudio(key) } })

        fun List<DownloadItem>.toTitle(): SavedTitle {
            val title = first().record.title
            val size = formatBytes(sumOf { it.size })
            val isShow = title.episode != null
            val keptShow = keptShows.find { it.id == title.episode?.showId }
            return SavedTitle(
                id = (title.episode?.showId ?: title.mediaId).value,
                name = title.name,
                detail = "${if (isShow) episodesLabel(count()) else "Movie"} · $size",
                items = map { it.toItem() },
                imageId = title.episode?.showId ?: title.mediaId,
                isKept = keptShow != null,
                onRemove = {
                    perform {
                        // Else its next episodes take their place.
                        keptShow?.let { downloads.keepEpisodes(it.id, it.name, 0) }
                        forEach { downloads.remove(it.mediaLinkId) }
                    }
                },
            )
        }

        fun AudioDownloadItem.toTitle(): SavedTitle {
            val item = toItem()
            return SavedTitle(
                id = item.id,
                name = item.name,
                detail = listOfNotNull(item.detail, item.status).joinToString(" · "),
                items = listOf(item),
                imageId = item.imageId,
                isSquare = true,
                onRemove = item.onRemove,
            )
        }

        val (completeVideos, otherVideos) = videos.orEmpty().partition { it.status == DownloadStatus.Complete }
        val (completeAudio, otherAudio) = audio.orEmpty().partition { it.status == DownloadStatus.Complete }
        val isKnown = videos != null && audio != null
        return SavedScreenModel(
            saving = if (isKnown) otherVideos.map { it.toItem() } + otherAudio.map { it.toItem() } else null,
            titles = if (isKnown) {
                completeVideos.groupBy { it.record.title.run { episode?.showId ?: mediaId } }.values.map { it.toTitle() } +
                    completeAudio.map { it.toTitle() }
            } else {
                null
            },
            usedSpace = remember(videos, audio) { usedSpace(videos.orEmpty(), audio.orEmpty()) },
            freeSpace = freeSpace,
            message = message,
            onMessageShown = { message = null },
            onSettingsClicked = props.onSettingsClicked,
        )
    }
}
