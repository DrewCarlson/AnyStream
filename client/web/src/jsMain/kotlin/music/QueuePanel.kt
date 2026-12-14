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
import anystream.components.ContextMenuItem
import anystream.components.rememberContextMenuState
import anystream.presentation.music.MusicQueue
import org.jetbrains.compose.web.dom.*

/** What plays after the current track, above the bar. */
@Composable
internal fun QueuePanel(
    player: MusicPlayer,
    queue: MusicQueue,
) {
    val menu = rememberContextMenuState()
    val upcoming = queue.upcoming
    Div({
        classes("as-music-queue")
        attr("role", "region")
        attr("aria-label", "Up next")
        // Otherwise a long one can't be scrolled without a mouse.
        attr("tabindex", "0")
    }) {
        H2 { Text("Up next") }
        if (upcoming.isNotEmpty()) {
            Ol({ classes("as-music-tracks") }) {
                upcoming.forEach { (index, track) ->
                    Li({ classes("as-music-item") }) {
                        Button({
                            classes("as-music-row")
                            attr("type", "button")
                            attr("aria-label", "Play ${track.title}, ${track.artist}")
                            onClick { player.jumpTo(index) }
                        }) {
                            Cover(track.coverId, 100)
                            Span({ classes("as-music-names") }) {
                                Span({ classes("as-music-title") }) { Text(track.title) }
                                Span({ classes("as-music-muted") }) { Text(track.artist) }
                            }
                        }
                        MusicMenuButton(track.title, menu) { queueItems(player, queue, index) }
                    }
                }
            }
        }
        queue.endNote?.let { P({ classes("as-music-muted") }) { Text(it) } }
    }
    menu.Render()
}

private fun queueItems(
    player: MusicPlayer,
    queue: MusicQueue,
    index: Int,
): List<ContextMenuItem> {
    val next = queue.position + 1
    return listOfNotNull(
        ContextMenuItem.action("Play next", icon = "bi-skip-end") { player.moveTo(index, next) }.takeIf { index > next + 1 },
        ContextMenuItem.action("Move up", icon = "bi-arrow-up") { player.moveTo(index, index - 1) }.takeIf { index > next },
        ContextMenuItem
            .action("Move down", icon = "bi-arrow-down") { player.moveTo(index, index + 1) }
            .takeIf { index < queue.tracks.lastIndex },
        ContextMenuItem.action("Remove from queue", icon = "bi-x-lg") { player.removeAt(index) },
    )
}
