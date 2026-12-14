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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.CardImage
import anystream.components.CardLink
import anystream.components.ControlSelect
import anystream.components.PosterImage
import anystream.components.activity.BiIcon
import anystream.models.MetadataId
import anystream.models.api.AudiobookResponse
import anystream.playerMediaLinkId
import anystream.presentation.audiobook.AUDIOBOOK_SKIP
import anystream.presentation.audiobook.audiobookLabel
import anystream.presentation.audiobook.authorNames
import anystream.presentation.audiobook.chapterTitle
import anystream.presentation.audiobook.nextChapterStart
import anystream.presentation.audiobook.speedLabel
import anystream.presentation.music.MusicQueue
import anystream.presentation.music.RepeatMode
import anystream.presentation.player.SleepTime
import anystream.screens.spoken
import anystream.util.formatted
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.dom.*
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

/** Like the steps in the apps. */
private val SPEEDS = (5..30).map { it / 10f }

private enum class MusicPanel { LYRICS, QUEUE }

/** What is playing, below every page. A video takes its place. */
@Composable
internal fun MusicBar(player: MusicPlayer) {
    val queue = player.queue ?: return
    val video by playerMediaLinkId.collectAsState()
    if (video != null) return
    val track = queue.current
    var panel by remember { mutableStateOf<MusicPanel?>(null) }
    val book = player.book
    val url = if (book == null) "/album/${track.albumId}" else "/audiobook/${book.book.id}"
    Div({
        classes("as-music-bar")
        attr("role", "region")
        attr("aria-label", "Music player")
    }) {
        when (panel.takeIf { book == null }) {
            MusicPanel.LYRICS -> LyricsPanel(player)
            MusicPanel.QUEUE -> QueuePanel(player, queue)
            null -> Unit
        }
        SeekInput(player)
        Div({
            classes("as-music-controls")
            if (book != null) classes("is-book")
        }) {
            Div({ classes("as-music-track") }) {
                Cover(track.coverId, 100)
                Div({ classes("as-music-names") }) {
                    CardLink(url, { classes("as-music-title") }) { Text(track.title) }
                    val error = player.errorMessage
                    if (error == null) {
                        Div({ classes("as-music-muted") }) { if (book == null) Text(track.artist) else ChapterName(player, book) }
                    } else {
                        Div({
                            classes("as-music-error")
                            attr("role", "alert")
                        }) { Text(error) }
                    }
                }
            }
            if (book == null) {
                TrackControls(player, queue)
                PanelButton("bi-card-text", "Lyrics", MusicPanel.LYRICS, panel) { panel = it }
                PanelButton("bi-music-note-list", "Up next", MusicPanel.QUEUE, panel) { panel = it }
            } else {
                BookControls(player, book)
            }
            Span({ classes("as-music-time") }) { Text("${player.shownPosition.formatted()} / ${player.shownDuration.formatted()}") }
            ControlButton("bi-x-lg", if (book == null) "Stop the music" else "Close the player") { player.stop() }
        }
    }
}

/** Only one panel is open at a time. */
@Composable
private fun PanelButton(
    icon: String,
    label: String,
    panel: MusicPanel,
    openPanel: MusicPanel?,
    onChange: (MusicPanel?) -> Unit,
) {
    val isOpen = panel == openPanel
    ControlButton(icon, label, isPressed = isOpen) { onChange(if (isOpen) null else panel) }
}

@Composable
private fun PlayPauseButton(player: MusicPlayer) {
    val label = if (player.isPlaying) "Pause" else "Play"
    ControlButton(if (player.isPlaying) "bi-pause-fill" else "bi-play-fill", label, isBusy = player.isLoading && player.isPlaying) {
        player.togglePlaying()
    }
}

@Composable
private fun TrackControls(
    player: MusicPlayer,
    queue: MusicQueue,
) {
    ControlButton("bi-shuffle", "Shuffle", isPressed = queue.isShuffled) { player.setShuffled(!queue.isShuffled) }
    ControlButton("bi-skip-start-fill", "Previous track") { player.previous() }
    PlayPauseButton(player)
    ControlButton("bi-skip-end-fill", "Next track", isEnabled = queue.next != null) { player.next() }
    val repeat = when (queue.repeat) {
        RepeatMode.OFF -> "Repeat"
        RepeatMode.ALL -> "Repeat all"
        RepeatMode.ONE -> "Repeat this track"
    }
    val icon = if (queue.repeat == RepeatMode.ONE) "bi-repeat-1" else "bi-repeat"
    ControlButton(icon, repeat, isPressed = queue.repeat != RepeatMode.OFF) { player.setRepeat(queue.repeat.next()) }
}

@Composable
private fun BookControls(
    player: MusicPlayer,
    book: AudiobookResponse,
) {
    if (book.chapters.isNotEmpty()) ControlButton("bi-skip-start-fill", "Previous chapter") { player.previousChapter() }
    ControlButton("bi-arrow-counterclockwise", "Back 30 seconds") { player.skip(-AUDIOBOOK_SKIP) }
    PlayPauseButton(player)
    ControlButton("bi-arrow-clockwise", "Forward 30 seconds") { player.skip(AUDIOBOOK_SKIP) }
    if (book.chapters.isNotEmpty()) {
        val hasNext by remember(player, book) { derivedStateOf { book.nextChapterStart(player.shownPosition) != null } }
        ControlButton("bi-skip-end-fill", "Next chapter", isEnabled = hasNext) { player.nextChapter() }
    }
    val speeds = remember(book.speed) { (SPEEDS + book.speed).distinct().sorted().map { it to it.speedLabel } }
    ControlSelect("Speed", speeds, book.speed) { player.chooseSpeed(it) }
    val sleep by player.sleepTimer.state.collectAsState()
    val times = remember { listOf<Pair<SleepTime?, String>>(null to "Off") + SleepTime.entries.map { it to it.audiobookLabel } }
    ControlSelect("Sleep", times, sleep?.time) { player.sleepTimer.choose(it) }
}

/** The authors of a book without chapters. */
@Composable
private fun ChapterName(
    player: MusicPlayer,
    book: AudiobookResponse,
) {
    val chapter by remember(player, book) { derivedStateOf { book.chapterAt(player.shownPosition) } }
    Text(if (chapter < 0) book.book.authorNames else book.chapterTitle(chapter))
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
    val position = dragged ?: player.shownPosition.toDouble(SECONDS)
    val duration = player.shownDuration.toDouble(SECONDS)
    Input(InputType.Range) {
        classes("as-music-seek")
        attr("aria-label", "Position")
        attr("aria-valuetext", "${position.seconds.spoken()} of ${player.shownDuration.spoken()}")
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
