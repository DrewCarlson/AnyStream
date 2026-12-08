/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.CardImage
import anystream.components.CardLink
import anystream.components.PosterImage
import anystream.components.activity.BiIcon
import anystream.models.MetadataId
import anystream.playerMediaLinkId
import anystream.presentation.music.RepeatMode
import anystream.screens.spoken
import anystream.util.formatted
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.dom.*
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

/** What is playing, below every page. A video takes its place. */
@Composable
internal fun MusicBar(player: MusicPlayer) {
    val queue = player.queue ?: return
    val video by playerMediaLinkId.collectAsState()
    if (video != null) return
    val track = queue.current
    var showsLyrics by remember { mutableStateOf(false) }
    Div({
        classes("as-music-bar")
        attr("role", "region")
        attr("aria-label", "Music player")
    }) {
        if (showsLyrics) LyricsPanel(player)
        SeekInput(player)
        Div({ classes("as-music-controls") }) {
            Div({ classes("as-music-track") }) {
                Cover(track.coverId, 100)
                Div({ classes("as-music-names") }) {
                    CardLink("/album/${track.albumId}", { classes("as-music-title") }) { Text(track.title) }
                    val error = player.errorMessage
                    if (error == null) {
                        Div({ classes("as-music-muted") }) { Text(track.artist) }
                    } else {
                        Div({
                            classes("as-music-error")
                            attr("role", "alert")
                        }) { Text(error) }
                    }
                }
            }
            ControlButton("bi-shuffle", "Shuffle", isPressed = queue.isShuffled) { player.setShuffled(!queue.isShuffled) }
            ControlButton("bi-skip-start-fill", "Previous track") { player.previous() }
            val label = if (player.isPlaying) "Pause" else "Play"
            ControlButton(if (player.isPlaying) "bi-pause-fill" else "bi-play-fill", label, isBusy = player.isLoading && player.isPlaying) {
                player.togglePlaying()
            }
            ControlButton("bi-skip-end-fill", "Next track", isEnabled = queue.next != null) { player.next() }
            val repeat = when (queue.repeat) {
                RepeatMode.OFF -> "Repeat"
                RepeatMode.ALL -> "Repeat all"
                RepeatMode.ONE -> "Repeat this track"
            }
            val icon = if (queue.repeat == RepeatMode.ONE) "bi-repeat-1" else "bi-repeat"
            ControlButton(icon, repeat, isPressed = queue.repeat != RepeatMode.OFF) { player.setRepeat(queue.repeat.next()) }
            ControlButton("bi-card-text", "Lyrics", isPressed = showsLyrics) { showsLyrics = !showsLyrics }
            Span({ classes("as-music-time") }) { Text("${player.position.formatted()} / ${player.duration.formatted()}") }
            ControlButton("bi-x-lg", "Stop the music") { player.stop() }
        }
    }
}

@Composable
internal fun Cover(
    coverId: MetadataId?,
    width: Int,
) {
    Div({
        classes("as-music-cover")
        attr("aria-hidden", "true")
    }) { PosterImage(listOfNotNull(coverId?.let(::CardImage)), "", width, icon = "bi-music-note-beamed") }
}

@Composable
private fun SeekInput(player: MusicPlayer) {
    // The music only follows once the user lets go.
    var dragged by remember { mutableStateOf<Double?>(null) }
    val position = dragged ?: player.position.toDouble(SECONDS)
    val duration = player.duration.toDouble(SECONDS)
    Input(InputType.Range) {
        classes("as-music-seek")
        attr("aria-label", "Position")
        attr("aria-valuetext", "${position.seconds.spoken()} of ${player.duration.spoken()}")
        attr("min", "0")
        attr("max", duration.toString())
        attr("step", "1")
        if (duration <= 0) disabled()
        val share = if (duration > 0) position / duration * 100 else 0.0
        style { property("--played", "$share%") }
        value(position)
        onInput { dragged = it.value?.toDouble() }
        onChange {
            dragged?.let { target -> player.seekTo(target.seconds) }
            dragged = null
        }
    }
}

@Composable
private fun ControlButton(
    icon: String,
    label: String,
    isEnabled: Boolean = true,
    isPressed: Boolean? = null,
    isBusy: Boolean = false,
    onClick: () -> Unit,
) {
    Button({
        classes("as-iconbtn")
        if (isPressed == true) classes("is-active")
        attr("type", "button")
        attr("aria-label", label)
        attr("title", label)
        if (isPressed != null) attr("aria-pressed", isPressed.toString())
        if (isBusy) attr("aria-busy", "true")
        if (!isEnabled) disabled()
        onClick { onClick() }
    }) { BiIcon(icon) }
}
