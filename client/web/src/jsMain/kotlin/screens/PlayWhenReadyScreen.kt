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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import anystream.LocalAnyStreamClient
import anystream.components.DialogFrame
import anystream.components.media.Artwork
import anystream.components.media.MediaArtwork
import anystream.components.media.MediaIcon
import anystream.components.media.TitleProgressView
import anystream.playerMediaLinkId
import anystream.presentation.media.KnownTitle
import anystream.presentation.requests.PlayWhenReadyModel
import anystream.presentation.requests.PlayWhenReadyPresenter
import anystream.presentation.requests.PlayWhenReadyProps
import anystream.presentation.requests.TitleStatusPresenter
import anystream.presentation.requests.TitleStep
import anystream.util.rememberPageVisible
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.await
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.events.Event
import kotlin.js.Promise

/** What the user waits for on the whole page. Like the player it stays when the page below it changes. */
val waitingTitle = MutableStateFlow<WaitingTitle?>(null)

class WaitingTitle(
    val title: KnownTitle,
    /** False for a title that only the metadata provider knows. */
    val isStored: Boolean,
)

@Composable
fun PlayWhenReady() {
    val waiting by waitingTitle.collectAsState()
    waiting?.let { key(it) { WaitingScreen(it) } }
}

@Composable
private fun WaitingScreen(waiting: WaitingTitle) {
    val client = LocalAnyStreamClient.current
    val presenter = remember(client) { PlayWhenReadyPresenter(client, TitleStatusPresenter(client)) }
    val isVisible = rememberPageVisible()
    val model = presenter.model(
        PlayWhenReadyProps(
            titleId = waiting.title.id,
            isStored = waiting.isStored,
            known = waiting.title,
            isVisible = isVisible,
            onPlay = {
                waitingTitle.value = null
                playerMediaLinkId.value = it
            },
        ),
    )
    KeepScreenOn(isVisible)
    // Back leaves it together with the page below.
    DisposableEffect(Unit) {
        val close: (Event) -> Unit = { waitingTitle.value = null }
        window.addEventListener("popstate", close)
        onDispose { window.removeEventListener("popstate", close) }
    }
    PlayWhenReadyPage(model, onClose = { waitingTitle.value = null })
}

@Composable
internal fun PlayWhenReadyPage(
    model: PlayWhenReadyModel,
    onClose: () -> Unit,
) {
    DialogFrame(model.title.ifEmpty { "Play when ready" }, onClose, { classes("as-waiting") }) {
        Div({
            classes("as-media-backdrop")
            attr("aria-hidden", "true")
        }) {
            val pictures = model.pictures
            val earlierUrl = pictures.backdropUrl ?: pictures.posterUrl
            when (val id = model.storedId) {
                null -> Artwork(url = null, "backdrop", "", earlierUrl)
                else -> MediaArtwork(id, "backdrop", "", 1920, earlierUrl)
            }
        }
        Button({
            classes("as-media-back")
            type(ButtonType.Button)
            attr("aria-label", "Back")
            onClick { onClose() }
        }) { MediaIcon("chevron-left") }
        Div({ classes("as-waiting-content") }) {
            H1 { Text(model.title) }
            model.episode?.let { P({ classes("as-waiting-episode") }) { Text(it) } }
            val progress = model.progress
            if (progress == null) {
                Div({
                    classes("spinner-border")
                    attr("role", "status")
                    attr("aria-label", "Loading")
                })
            } else {
                TitleProgressView(progress)
                if (progress.step != TitleStep.PROBLEM) P({ classes("as-waiting-hint") }) { Text("Starts playing when it's ready") }
            }
            model.ready?.let { ready ->
                Button({
                    classes("as-btn-secondary", "as-waiting-ready")
                    type(ButtonType.Button)
                    onClick { ready.onPlay() }
                }) {
                    MediaIcon("play-fill")
                    Text(ready.label)
                }
            }
        }
    }
}

/** Browsers forget it when the page is hidden. */
@Composable
private fun KeepScreenOn(isVisible: Boolean) {
    LaunchedEffect(isVisible) {
        if (!isVisible) return@LaunchedEffect
        val wakeLock = window.navigator.asDynamic().wakeLock ?: return@LaunchedEffect
        val lock = try {
            (wakeLock.request("screen") as Promise<dynamic>).await()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Not with an empty battery, for example.
            return@LaunchedEffect
        }
        try {
            awaitCancellation()
        } finally {
            lock.release()
        }
    }
}
