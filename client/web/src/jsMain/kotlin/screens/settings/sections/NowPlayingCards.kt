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
package anystream.screens.settings.sections

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.Avatar
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.components.activity.BiIcon
import anystream.models.api.Notification
import anystream.models.api.PlaybackSessions
import anystream.presentation.server.PlayingSession
import anystream.presentation.server.toPlaying
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.css.percent
import org.jetbrains.compose.web.css.width
import org.jetbrains.compose.web.dom.DDescription
import org.jetbrains.compose.web.dom.DList
import org.jetbrains.compose.web.dom.DTerm
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Img
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul

private const val STOP_FAILED = "Couldn't stop playback. Try again."

/** What everyone plays right now, for administrators. */
@Composable
internal fun NowPlaying() {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val loaded = rememberLoaded { client.admin.getPlaybackSessions() }
    // Only sent when something changes.
    var update by remember { mutableStateOf<PlaybackSessions?>(null) }

    suspend fun reload() {
        loaded.load()
        if (!loaded.hasFailed) update = null
    }
    LaunchedEffect(client) {
        client.notifications.notifications.collect { notification ->
            when (notification) {
                is Notification.PlaybackSessionsUpdate -> update = notification.sessions
                is Notification.SessionReady -> launch { reload() }
                else -> Unit
            }
        }
    }

    fun stop(session: PlayingSession) {
        val question = "Stop ${session.title} for ${session.userName}? They can start it again."
        if (!window.confirm(question)) return
        scope.launch {
            try {
                val isStopped = client.stream.stopStreamSession(session.id)
                reload()
                // It can also have ended by itself.
                val isGone = isStopped || loaded.value?.sessions?.none { it.id == session.id } == true
                if (!isGone) toaster.show(STOP_FAILED, ToastLevel.Error)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                toaster.show(STOP_FAILED, ToastLevel.Error)
            }
        }
    }

    val playing = update ?: loaded.value
    if (playing == null) {
        LoadingState(loaded, "Couldn't load what's playing.")
        return
    }
    val sessions = remember(playing) { playing.toPlaying(client) }
    if (sessions.isEmpty()) {
        P({ classes("as-setting-hint") }) { Text("Nothing is playing") }
        return
    }
    Ul({
        classes("list-unstyled", "as-playing")
        attr("aria-label", "Now playing")
    }) {
        sessions.forEach { session -> key(session.id.value) { PlayingCard(session, onStop = { stop(session) }) } }
    }
}

private val PlayingSession.userName: String get() = user?.displayName ?: "this user"

@Composable
private fun PlayingCard(
    session: PlayingSession,
    onStop: () -> Unit,
) {
    Li({ classes("as-playing-card") }) {
        PlayingImage(session)
        Div({ classes("as-playing-text") }) {
            Div({ classes("as-playing-header") }) {
                Div({ classes("as-setting-text") }) {
                    Div({ classes("as-playing-title") }) { Text(session.title) }
                    session.subtitle?.let { Div({ classes("as-setting-hint") }) { Text(it) } }
                }
                SettingsButton("Stop", "Stop ${session.title} for ${session.userName}") { onStop() }
            }
            Div({ classes("as-playing-user") }) {
                Avatar(session.user?.displayName, size = 24, color = session.user?.avatarColor)
                Div { Text(listOfNotNull(session.user?.displayName ?: "Unknown user", session.device).joinToString(" · ")) }
            }
            PlayingProgress(session)
            session.method?.let { Div({ classes("as-setting-label") }) { Text(it) } }
            session.reason?.let { Div({ classes("as-setting-hint") }) { Text(it) } }
            if (session.details.isNotEmpty()) {
                DList({ classes("as-playing-details") }) {
                    session.details.forEach { detail ->
                        DTerm { Text(detail.label) }
                        DDescription { Text(detail.text) }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayingProgress(session: PlayingSession) {
    Div {
        session.progress?.let { progress ->
            Div({
                classes("as-download-progress")
                attr("aria-hidden", "true")
            }) { Div({ style { width((progress * 100).percent) } }) }
        }
        Div({ classes("as-playing-time") }) {
            Span { Text(listOfNotNull("Paused".takeIf { session.isPaused }, session.time).joinToString(" · ")) }
            session.timeLeft?.let { Span { Text(it) } }
        }
    }
}

/** Everything in it is also told by the text next to it. */
@Composable
private fun PlayingImage(session: PlayingSession) {
    Div({
        classes("as-playing-image")
        if (session.isCover) classes("is-cover")
        attr("aria-hidden", "true")
    }) {
        PlayingArtwork(session)
        session.frameUrl?.let { PlayingFrame(it) }
        if (session.isPaused) Div({ classes("as-playing-paused") }) { BiIcon("bi-pause-fill") }
    }
}

@Composable
private fun PlayingArtwork(session: PlayingSession) {
    var failed by remember(session.artworkUrls) { mutableIntStateOf(0) }
    val url = session.artworkUrls.getOrNull(failed)
    if (url == null) {
        BiIcon(if (session.isCover) "bi-music-note-beamed" else "bi-film")
        return
    }
    key(url) {
        Img(url) {
            ref { element ->
                element.onerror = { _, _, _, _, _ ->
                    failed++
                    null
                }
                onDispose { element.onerror = null }
            }
        }
    }
}

/** The former frame stays until the one at [url] is loaded. */
@Composable
private fun PlayingFrame(url: String) {
    var shown by remember { mutableStateOf<String?>(null) }
    listOfNotNull(shown, url).distinct().forEach { frame ->
        key(frame) {
            Img(frame) {
                if (frame != shown) classes("is-loading")
                ref { element ->
                    element.onload = {
                        shown = frame
                        null
                    }
                    onDispose { element.onload = null }
                }
            }
        }
    }
}
