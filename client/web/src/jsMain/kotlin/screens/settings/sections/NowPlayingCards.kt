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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.Avatar
import anystream.components.CardLink
import anystream.components.ErrorBar
import anystream.components.activity.BiIcon
import anystream.components.activity.CardGroup
import anystream.models.PlaybackSessionId
import anystream.presentation.server.PlayingSession
import anystream.presentation.server.PlayingText
import anystream.presentation.server.methodLine
import anystream.presentation.server.networkName
import anystream.presentation.server.nowPlaying
import anystream.presentation.server.people
import anystream.presentation.server.playingSummary
import anystream.presentation.server.progress
import anystream.presentation.server.rememberPosition
import anystream.presentation.server.spokenText
import anystream.presentation.server.stateLabel
import anystream.presentation.server.toCards
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.css.percent
import org.jetbrains.compose.web.css.width
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Img
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul
import kotlin.time.Duration

private const val SHOWN_CARDS = 6

internal fun playingUrl(id: PlaybackSessionId): String = "/settings/dashboard/playing/${id.value}"

/** What everyone plays right now, for administrators. */
@Composable
internal fun NowPlaying() {
    val model = nowPlaying(LocalAnyStreamClient.current)
    val sessions = model.sessions
    CardGroup(PlayingText.TITLE, sessions?.let(::playingSummary)) {
        when {
            sessions != null -> PlayingCards(sessions)
            model.hasFailed -> ErrorBar(PlayingText.FAILED, model.onRetry)
            else -> LoadingText()
        }
    }
}

@Composable
private fun PlayingCards(sessions: List<PlayingSession>) {
    val cards = remember(sessions) { sessions.toCards() }
    if (cards.isEmpty()) {
        Div({ classes("as-playing-empty") }) {
            BiIcon("bi-play-circle")
            Text(PlayingText.NOTHING)
        }
        return
    }
    var showsAll by remember { mutableStateOf(false) }
    Ul({
        classes("list-unstyled", "as-playing")
        attr("aria-label", PlayingText.TITLE)
    }) {
        cards.take(if (showsAll) cards.size else SHOWN_CARDS).forEach { session ->
            key(session.id.value) { Li { PlayingCard(session) } }
        }
    }
    if (cards.size > SHOWN_CARDS) {
        Button({
            classes("as-chip-action")
            type(ButtonType.Button)
            onClick { showsAll = !showsAll }
        }) { Text(if (showsAll) PlayingText.SHOW_FEWER else PlayingText.showAll(cards.size)) }
    }
}

@Composable
private fun PlayingCard(session: PlayingSession) {
    val position = rememberPosition(session)
    CardLink(playingUrl(session.id), {
        classes("as-playing-card")
        attr("aria-label", session.spokenText(position))
    }) {
        PlayingArtwork(session)
        Div({ classes("as-playing-text") }) {
            Div({ classes("as-playing-title") }) { Text(session.title) }
            Div({ classes("as-playing-quiet") }) { Text(session.subtitle.orEmpty()) }
            Div({ classes("as-playing-user") }) {
                PlayingAvatars(session)
                Span { Text(listOfNotNull(session.people, session.device).joinToString(" · ")) }
                if (session.isRemote == true) {
                    Span({
                        classes("as-playing-remote")
                        title(session.networkName.orEmpty())
                    }) { BiIcon("bi-globe2") }
                }
            }
            PlayingBar(session, position)
            Div({ classes("as-playing-bottom") }) {
                Span({
                    classes("as-playing-method")
                    if (session.isConverted) classes("is-converted")
                }) {
                    session.methodLine?.let {
                        BiIcon(session.methodIcon)
                        Span { Text(it) }
                    }
                }
                session.stateLabel(position)?.let { Span({ classes("as-playing-time") }) { Text(it) } }
            }
        }
    }
}

internal val PlayingSession.methodIcon: String get() = if (isConverted) "bi-cpu" else "bi-play-circle"

@Composable
internal fun PlayingAvatars(session: PlayingSession) {
    Span({ classes("as-playing-avatars") }) {
        if (session.group.size < 2) {
            Avatar(session.user?.displayName, size = 20, color = session.user?.avatarColor)
        } else {
            session.group.forEach { Avatar(it.displayName, size = 20, color = it.avatarColor) }
        }
    }
}

/** The text next to it tells the same. */
@Composable
internal fun PlayingBar(
    session: PlayingSession,
    position: Duration,
) {
    Div({
        classes("as-playing-bar")
        attr("aria-hidden", "true")
    }) { session.progress(position)?.let { progress -> Div({ style { width((progress * 100).percent) } }) } }
}

/** Everything in it is also told by the text next to it. */
@Composable
internal fun PlayingArtwork(session: PlayingSession) {
    var failed by remember(session.artworkUrls) { mutableIntStateOf(0) }
    Div({
        classes("as-playing-image")
        if (session.isCover) classes("is-cover")
        attr("aria-hidden", "true")
    }) {
        val url = session.artworkUrls.getOrNull(failed)
        if (url == null) {
            BiIcon(if (session.isCover) "bi-music-note-beamed" else "bi-film")
        } else {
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
        when {
            session.isPaused -> Div({ classes("as-playing-state") }) { BiIcon("bi-pause-fill") }
            session.isBuffering -> Div({ classes("as-playing-state") }) { BiIcon("bi-arrow-repeat", listOf("as-spin")) }
        }
    }
}
