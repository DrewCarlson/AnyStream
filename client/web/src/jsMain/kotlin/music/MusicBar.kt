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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.CardImage
import anystream.components.CardLink
import anystream.components.ControlSelect
import anystream.components.EscapeEffect
import anystream.components.IconButton
import anystream.components.PosterImage
import anystream.components.RangeInput
import anystream.models.MetadataId
import anystream.models.api.AudiobookResponse
import anystream.models.api.MusicTrack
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
import anystream.screens.CLOSE_PLAYER
import anystream.screens.StoredVolume
import anystream.screens.VolumeSlider
import anystream.screens.spoken
import anystream.screens.volumeIcon
import anystream.util.formatted
import app.softwork.routingcompose.Router
import kotlinx.browser.document
import kotlinx.browser.window
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLElement
import kotlin.math.ceil
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

/** Like the steps in the apps. */
private val SPEEDS = (5..30).map { it / 10f }

/** What is shown above the bar, in front of the page. */
private enum class BarPanel { LYRICS, QUEUE }

/** What is playing, below every page. A video takes its place. */
@Composable
internal fun MusicBar(player: MusicPlayer) {
    val queue = player.queue ?: return
    val video by playerMediaLinkId.collectAsState()
    if (video != null) return
    var chosenPanel by remember { mutableStateOf<BarPanel?>(null) }
    val book = player.book
    val panel = chosenPanel.takeUnless { book != null && (it == BarPanel.LYRICS || book.chapters.isEmpty()) }
    var expanded by remember { mutableStateOf(false) }
    val path by Router.current.getPath("/")
    LaunchedEffect(path) {
        // It covers the whole page there.
        if (window.innerWidth < 768) chosenPanel = null
    }
    if (expanded) MusicStage(player, queue) { expanded = false }
    Div({
        classes("as-music-bar")
        attr("role", "region")
        attr("aria-label", "Music player")
    }) {
        val closePanel = { chosenPanel = null }
        when (panel) {
            BarPanel.LYRICS -> PanelFrame("Lyrics", closePanel) { LyricsPanel(player) }
            BarPanel.QUEUE -> PanelFrame(if (book == null) "Queue" else "Chapters", closePanel) { QueuePanel(player, queue) }
            null -> Unit
        }
        SeekInput(player)
        Div({
            classes("as-music-controls")
            if (book != null) classes("is-book")
        }) {
            NowPlaying(player, queue.current) {
                chosenPanel = null
                expanded = true
            }
            Div({ classes("as-music-buttons") }) { if (book == null) TrackControls(player, queue) else BookControls(player, book) }
            Div({ classes("as-music-extras") }) {
                Span({ classes("as-music-time") }) { Text("${player.shownPosition.formatted()} / ${player.shownDuration.formatted()}") }
                if (book != null) BookOptions(player, book)
                if (book == null) {
                    PanelButton(BarPanel.LYRICS, panel, "Lyrics", "bi-chat-square-quote") { chosenPanel = it }
                    PanelButton(BarPanel.QUEUE, panel, "Queue", "bi-list-ul") { chosenPanel = it }
                } else if (book.chapters.isNotEmpty()) {
                    PanelButton(BarPanel.QUEUE, panel, "Chapters", "bi-list-ul") { chosenPanel = it }
                }
                if (player.canChangeVolume) Volume(player)
                IconButton("bi-x-lg", CLOSE_PLAYER) { player.stop() }
            }
        }
    }
}

@Composable
private fun NowPlaying(
    player: MusicPlayer,
    track: MusicTrack,
    expand: () -> Unit,
) {
    val book = player.book
    Div({ classes("as-music-track") }) {
        Button({
            classes("as-music-expand")
            attr("aria-label", "Expand player")
            attr("title", "Expand player")
            onClick { expand() }
        }) {
            Cover(track.coverId, 100)
            I({ classes("bi", "bi-chevron-up") })
        }
        Div({ classes("as-music-names") }) {
            val url = if (book == null) "/album/${track.albumId}" else "/audiobook/${book.book.id}"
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
}

@Composable
internal fun PanelFrame(
    title: String,
    onClose: () -> Unit,
    content: @Composable () -> Unit,
) {
    fun close() {
        // Otherwise the keyboard would start at the top of the page again.
        if (document.activeElement?.closest(".as-music-panel") != null) {
            (document.querySelector(".as-music-extras .as-iconbtn.active") as? HTMLElement)?.focus()
        }
        onClose()
    }
    EscapeEffect { close() }
    Div({ classes("as-music-panel") }) {
        Div({ classes("as-music-panel-header") }) {
            H2 { Text(title) }
            IconButton("bi-x-lg", "Close") { close() }
        }
        content()
    }
}

/** Shows [panel] or hides it again. */
@Composable
private fun PanelButton(
    panel: BarPanel,
    shown: BarPanel?,
    name: String,
    icon: String,
    onChange: (BarPanel?) -> Unit,
) {
    val isShown = panel == shown
    IconButton(icon, if (isShown) "Hide ${name.lowercase()}" else name, isActive = isShown) { onChange(panel.takeUnless { isShown }) }
}

@Composable
internal fun Volume(player: MusicPlayer) {
    val volume = player.volume
    Div({ classes("as-music-volume") }) {
        IconButton(volumeIcon(volume.volume, volume.isMuted), if (volume.isMuted) "Unmute" else "Mute") {
            player.changeVolume(volume.copy(isMuted = !volume.isMuted))
        }
        VolumeSlider(volume.volume, volume.isMuted) { player.changeVolume(StoredVolume(it, isMuted = false)) }
    }
}

@Composable
private fun PlayPauseButton(player: MusicPlayer) {
    IconButton(
        icon = if (player.isPlaying) "bi-pause-fill" else "bi-play-fill",
        label = if (player.isPlaying) "Pause" else "Play",
        attrs = {
            classes("as-music-play")
            if (player.isLoading && player.isPlaying) attr("aria-busy", "true")
        },
    ) { player.togglePlaying() }
}

@Composable
internal fun TrackControls(
    player: MusicPlayer,
    queue: MusicQueue,
) {
    val shuffle = if (queue.isShuffled) "Turn off shuffle" else "Shuffle"
    IconButton("bi-shuffle", shuffle, isActive = queue.isShuffled) { player.setShuffled(!queue.isShuffled) }
    IconButton("bi-skip-start-fill", "Previous track") { player.previous() }
    PlayPauseButton(player)
    IconButton("bi-skip-end-fill", "Next track", isEnabled = queue.next != null) { player.next() }
    val repeat = when (queue.repeat) {
        RepeatMode.OFF -> "Repeat"
        RepeatMode.ALL -> "Repeat this track"
        RepeatMode.ONE -> "Turn off repeat"
    }
    val icon = if (queue.repeat == RepeatMode.ONE) "bi-repeat-1" else "bi-repeat"
    IconButton(icon, repeat, isActive = queue.repeat != RepeatMode.OFF) { player.setRepeat(queue.repeat.next()) }
}

@Composable
internal fun BookControls(
    player: MusicPlayer,
    book: AudiobookResponse,
) {
    if (book.chapters.isNotEmpty()) IconButton("bi-skip-start-fill", "Previous chapter") { player.previousChapter() }
    IconButton("bi-arrow-counterclockwise", "Back 30 seconds") { player.skip(-AUDIOBOOK_SKIP) }
    PlayPauseButton(player)
    IconButton("bi-arrow-clockwise", "Forward 30 seconds") { player.skip(AUDIOBOOK_SKIP) }
    if (book.chapters.isNotEmpty()) {
        val hasNext by remember(player, book) { derivedStateOf { book.nextChapterStart(player.shownPosition) != null } }
        IconButton("bi-skip-end-fill", "Next chapter", isEnabled = hasNext) { player.nextChapter() }
    }
}

@Composable
internal fun BookOptions(
    player: MusicPlayer,
    book: AudiobookResponse,
) {
    val speeds = remember(book.speed) { (SPEEDS + book.speed).distinct().sorted().map { it to it.speedLabel } }
    ControlSelect("Speed", speeds, book.speed) { player.chooseSpeed(it) }
    val sleep by player.sleepTimer.state.collectAsState()
    val times = remember { listOf<Pair<SleepTime?, String>>(null to "Off") + SleepTime.entries.map { it to it.audiobookLabel } }
    ControlSelect("Sleep", times, sleep?.time) { player.sleepTimer.choose(it) }
}

/** The authors of a book without chapters. */
@Composable
internal fun ChapterName(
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
internal fun SeekInput(player: MusicPlayer) {
    // The music only follows once the user lets go.
    var dragged by remember { mutableStateOf<Double?>(null) }
    val position = dragged ?: player.shownPosition.toDouble(SECONDS)
    val duration = player.shownDuration.toDouble(SECONDS)
    // The browser only moves in whole steps, so it would never reach a part of a second at the end.
    val end = ceil(duration)
    RangeInput(valueText = "${position.seconds.spoken()} of ${player.shownDuration.spoken()}") {
        classes("as-music-seek")
        attr("aria-label", "Position")
        attr("min", "0")
        attr("max", end.toString())
        attr("step", "1")
        if (duration <= 0) disabled()
        val share = if (duration > 0) position / duration * 100 else 0.0
        style { property("--played", "$share%") }
        value(if (position >= duration) end else position)
        onInput { dragged = it.value?.toDouble()?.coerceAtMost(duration) }
        onChange {
            dragged?.let { target -> player.seekTo(target.seconds) }
            dragged = null
        }
    }
}
