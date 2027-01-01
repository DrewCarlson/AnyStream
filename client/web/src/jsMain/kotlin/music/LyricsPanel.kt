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
package anystream.music

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import anystream.LocalAnyStreamClient
import anystream.models.Lyrics
import anystream.presentation.music.INSTRUMENTAL_LINE
import anystream.presentation.music.LyricsState
import anystream.presentation.music.message
import anystream.presentation.music.rememberLyrics
import anystream.presentation.music.rememberLyricsLine
import anystream.util.rememberDomElement
import kotlinx.browser.window
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLDivElement
import org.w3c.dom.HTMLElement
import kotlin.js.json
import kotlin.math.abs

/** The words of the current track, above the bar. Those with a time follow the music. */
@Composable
internal fun LyricsPanel(player: MusicPlayer) {
    val track = player.queue?.current ?: return
    val state = rememberLyrics(LocalAnyStreamClient.current.music, track.mediaLinkId, findStored = { null })
    Div({
        classes("as-music-lyrics")
        attr("role", "region")
        attr("aria-label", "Lyrics")
        // Otherwise long ones can't be scrolled without a mouse.
        attr("tabindex", "0")
    }) {
        val message = state.message
        when {
            message != null -> P({ attr("role", "status") }) { Text(message) }
            state is LyricsState.Loaded && state.lyrics.isSynchronized -> key(track.mediaLinkId) { SynchronizedLines(player, state.lyrics) }
            state is LyricsState.Loaded -> state.lyrics.lines.forEach { line -> P { Text(line.text) } }
        }
    }
}

@Composable
private fun ElementScope<HTMLDivElement>.SynchronizedLines(
    player: MusicPlayer,
    lyrics: Lyrics,
) {
    val current = rememberLyricsLine(lyrics, player.isPlaying && !player.isLoading, player::lyricsPosition)
    val element by rememberDomElement()
    LaunchedEffect(element, lyrics, current) {
        val panel = element ?: return@LaunchedEffect
        val line = panel.children.item(current ?: 0) as? HTMLElement ?: return@LaunchedEffect
        // Scroll only this panel. Jump immediately on a seek across several verses.
        val top = line.offsetTop - (panel.clientHeight - line.offsetHeight) / 2.0
        val nearby = abs(panel.scrollTop - top) < panel.clientHeight
        val animate = nearby && !window.matchMedia("(prefers-reduced-motion: reduce)").matches
        panel.asDynamic().scrollTo(json("top" to top, "behavior" to if (animate) "smooth" else "instant"))
    }
    lyrics.lines.forEachIndexed { index, line ->
        val start = line.start ?: return@forEachIndexed
        Button({
            classes("as-music-line")
            attr("type", "button")
            if (index == current) attr("aria-current", "true")
            onClick { player.seekTo(start) }
        }) { Text(line.text.ifEmpty { INSTRUMENTAL_LINE }) }
    }
}
