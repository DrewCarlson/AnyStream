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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.ContextMenuItem
import anystream.components.activity.BiIcon
import anystream.components.joinGroups
import anystream.components.rememberContextMenuState
import anystream.models.api.AudiobookResponse
import anystream.presentation.audiobook.chapterTitle
import anystream.presentation.music.MusicQueue
import anystream.util.formatted
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Ol
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.HTMLElement
import kotlin.time.Duration

private class QueueEntry(
    /** The same one keeps its element when it moves. */
    val id: Any,
    val title: String,
    val subtitle: String?,
    val duration: Duration,
)

/** The tracks in the order they are played in, or the chapters of a book. Above the bar like [LyricsPanel]. */
@Composable
internal fun QueuePanel(
    player: MusicPlayer,
    queue: MusicQueue,
) {
    val book = player.book
    if (book == null) Tracks(player, queue) else Chapters(player, book)
}

@Composable
private fun Tracks(
    player: MusicPlayer,
    queue: MusicQueue,
) {
    val menu = rememberContextMenuState()
    var movedTo by remember { mutableStateOf<Int?>(null) }
    val entries = remember(queue) { queue.playOrder.map { QueueEntry(it.id, it.title, it.artist, it.duration) } }

    fun move(
        from: Int,
        to: Int,
    ) {
        movedTo = to
        player.moveTo(from, to)
    }
    Entries(
        title = "Queue",
        entries = entries,
        current = queue.position,
        onPlay = player::jumpTo,
        note = queue.endNote,
    ) { index ->
        MusicMenuButton(entries[index].title, menu, place = index, isMoved = index == movedTo) {
            trackItems(queue, index, onMove = { move(index, it) }, onRemove = { player.removeAt(index) })
        }
    }
    // After the button has the focus. Later changes come from somewhere else.
    LaunchedEffect(entries) { movedTo = null }
    menu.Render()
}

private fun trackItems(
    queue: MusicQueue,
    index: Int,
    onMove: (to: Int) -> Unit,
    onRemove: () -> Unit,
): List<ContextMenuItem> {
    val isCurrent = index == queue.position
    // What was played already makes room for itself.
    val next = if (index < queue.position) queue.position else queue.position + 1
    return listOf(
        listOfNotNull(
            ContextMenuItem.action("Play next", icon = "bi-skip-end") { onMove(next) }.takeIf { !isCurrent && index != next },
            ContextMenuItem.action("Move up", icon = "bi-arrow-up") { onMove(index - 1) }.takeIf { index > 0 },
            ContextMenuItem.action("Move down", icon = "bi-arrow-down") { onMove(index + 1) }.takeIf { index < queue.tracks.lastIndex },
        ),
        listOfNotNull(ContextMenuItem.action("Remove from queue", icon = "bi-x-lg", onClick = onRemove).takeIf { !isCurrent }),
    ).joinGroups()
}

@Composable
private fun Chapters(
    player: MusicPlayer,
    book: AudiobookResponse,
) {
    val entries = remember(book) {
        book.chapters.mapIndexed { index, it -> QueueEntry(index, book.chapterTitle(index), null, it.duration) }
    }
    val current by remember(player, book) { derivedStateOf { book.chapterAt(player.shownPosition) } }
    Entries("Chapters", entries, current, onPlay = { player.playBook(book, book.chapters[it].start) })
}

/** @param options at the end of the row of an entry. */
@Composable
private fun Entries(
    title: String,
    entries: List<QueueEntry>,
    current: Int,
    onPlay: (index: Int) -> Unit,
    note: String? = null,
    options: @Composable (index: Int) -> Unit = {},
) {
    Div({
        classes("as-music-queue")
        attr("role", "region")
        attr("aria-label", title)
    }) {
        var list by remember { mutableStateOf<HTMLElement?>(null) }
        H2 { Text(title) }
        Ol({
            classes("as-music-tracks")
            ref { element ->
                list = element
                onDispose { list = null }
            }
        }) {
            entries.forEachIndexed { index, entry ->
                key(entry.id) {
                    Li({ classes("as-music-item") }) {
                        Button({
                            classes("as-music-row")
                            attr("type", "button")
                            attr("aria-label", listOfNotNull("Play ${entry.title}", entry.subtitle).joinToString(", "))
                            if (index == current) attr("aria-current", "true")
                            onClick { onPlay(index) }
                        }) {
                            RowNumber((index + 1).toString())
                            Span({ classes("as-music-names") }) {
                                Span({ classes("as-music-title") }) { Text(entry.title) }
                                entry.subtitle?.let { Span({ classes("as-music-muted") }) { Text(it) } }
                            }
                            if (entry.duration > Duration.ZERO) Span({ classes("as-music-muted") }) { Text(entry.duration.formatted()) }
                        }
                        options(index)
                    }
                }
            }
        }
        note?.let { P({ classes("as-music-muted") }) { Text(it) } }
        // Not when another one is moved past it.
        LaunchedEffect(list, entries.getOrNull(current)?.id) {
            // Unlike scrollIntoView this never moves the page.
            val row = list?.children?.item(current) as? HTMLElement ?: return@LaunchedEffect
            val panel = list?.parentElement ?: return@LaunchedEffect
            panel.scrollTop = row.offsetTop - (panel.clientHeight - row.offsetHeight) / 2.0
        }
    }
}

/** The number of a track, or a symbol while it plays or has the mouse. */
@Composable
internal fun RowNumber(number: String) {
    Span({ classes("as-music-number") }) {
        Span { Text(number) }
        BiIcon("bi-play-fill")
        BiIcon("bi-volume-up-fill")
    }
}
