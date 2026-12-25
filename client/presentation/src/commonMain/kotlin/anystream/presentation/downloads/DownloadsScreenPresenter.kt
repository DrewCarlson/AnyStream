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
import anystream.client.downloads.DownloadException
import anystream.client.downloads.Downloads
import anystream.models.MediaLinkId
import anystream.presentation.core.Presenter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

private val FREE_SPACE_INTERVAL = 2.seconds

data class DownloadsScreenProps(
    val onPlay: (MediaLinkId) -> Unit,
)

/** @param downloads null when this platform can't download, nothing leads to the screen then. */
@SingleIn(AppScope::class)
@Inject
class DownloadsScreenPresenter(
    private val downloads: Downloads? = null,
) : Presenter<DownloadsScreenProps, DownloadsScreenModel> {
    @Composable
    override fun model(props: DownloadsScreenProps): DownloadsScreenModel {
        val downloads = downloads ?: return DownloadsScreenModel(items = emptyList())
        val scope = rememberCoroutineScope()
        val items by downloads.items.collectAsState()
        val audio by downloads.audio.collectAsState()
        val allowsMobileData by remember { downloads.allowsMobileData }.collectAsState(false)
        val quality by remember { downloads.quality }.collectAsState(null)
        val keptShows by remember { downloads.keptShows }.collectAsState(emptyList())
        val freeSpace by produceState(0L) {
            // Files are deleted in the background, and other apps need space as well.
            while (true) {
                value = downloads.freeSpace()
                delay(FREE_SPACE_INTERVAL)
            }
        }
        var message by remember { mutableStateOf<String?>(null) }
        return DownloadsScreenModel(
            items = items,
            freeSpace = freeSpace,
            allowsMobileData = allowsMobileData,
            onSetAllowsMobileData = downloads::setAllowsMobileData,
            quality = quality,
            onSetQuality = { scope.launchDownloadTask({ message = it }) { downloads.setQuality(it) } },
            keptShows = keptShows,
            onKeepEpisodes = { show, count ->
                scope.launchDownloadTask({ message = it }) { downloads.keepEpisodes(show.id, show.name, count) }
            },
            onPlay = props.onPlay,
            onRemove = { item -> scope.launchDownloadTask({ message = it }) { downloads.remove(item.mediaLinkId) } },
            onRetry = { item -> scope.launchDownloadTask({ message = it }) { downloads.retry(item.mediaLinkId) } },
            audio = audio.orEmpty(),
            onRemoveAudio = { item -> scope.launchDownloadTask({ message = it }) { downloads.removeAudio(item.key) } },
            onRetryAudio = { item -> scope.launchDownloadTask({ message = it }) { downloads.retryAudio(item.key) } },
            message = message,
            onMessageShown = { message = null },
        )
    }
}

/** @param onError gets what the user should know when [task] fails. */
internal fun CoroutineScope.launchDownloadTask(
    onError: (String) -> Unit,
    task: suspend () -> Unit,
) = launch {
    try {
        task()
    } catch (e: CancellationException) {
        throw e
    } catch (e: DownloadException) {
        onError(e.message)
    } catch (e: Exception) {
        println("[downloads] failed: $e")
        onError("Something went wrong on this device. Try again.")
    }
}
