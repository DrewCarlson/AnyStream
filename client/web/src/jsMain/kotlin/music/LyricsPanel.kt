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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import anystream.LocalAnyStreamClient
import anystream.models.Lyrics
import anystream.presentation.music.INSTRUMENTAL_LINE
import anystream.presentation.music.LyricsState
import anystream.presentation.music.message
import anystream.presentation.music.rememberLyrics
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLElement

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
            state is LyricsState.Loaded && state.lyrics.isSynchronized -> SynchronizedLines(player, state.lyrics)
            state is LyricsState.Loaded -> state.lyrics.lines.forEach { line -> P { Text(line.text) } }
        }
    }
}

@Composable
private fun SynchronizedLines(
    player: MusicPlayer,
    lyrics: Lyrics,
) {
    val current by remember(lyrics) { derivedStateOf { lyrics.findLine(player.shownPosition) } }
    val elements = remember(lyrics) { mutableStateMapOf<Int, HTMLElement>() }
    LaunchedEffect(lyrics, current) {
        val line = elements[current ?: return@LaunchedEffect] ?: return@LaunchedEffect
        // Unlike scrollIntoView this never moves the page.
        val panel = line.parentElement ?: return@LaunchedEffect
        panel.scrollTop = line.offsetTop - (panel.clientHeight - line.offsetHeight) / 2.0
    }
    lyrics.lines.forEachIndexed { index, line ->
        val start = line.start ?: return@forEachIndexed
        Button({
            classes("as-music-line")
            attr("type", "button")
            if (index == current) attr("aria-current", "true")
            onClick { player.seekTo(start) }
            ref { element ->
                elements[index] = element
                onDispose { elements -= index }
            }
        }) { Text(line.text.ifEmpty { INSTRUMENTAL_LINE }) }
    }
}
