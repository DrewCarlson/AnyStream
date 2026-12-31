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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.ContextMenuItem
import anystream.components.ContextMenuState
import anystream.components.Toaster
import anystream.components.activity.BiIcon
import anystream.models.api.MusicTrack
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLElement

/** Adds [tracks] to what is playing. */
internal fun MusicPlayer.queueItems(
    tracks: List<MusicTrack>,
    toaster: Toaster,
): List<ContextMenuItem> {
    if (tracks.isEmpty()) return emptyList()
    return queueItems(toaster) { use -> use(tracks) }
}

/** @param withTracks loads the tracks first. */
internal fun MusicPlayer.queueItems(
    toaster: Toaster,
    withTracks: ((List<MusicTrack>) -> Unit) -> Unit,
): List<ContextMenuItem> =
    listOf(
        ContextMenuItem.action("Play next", icon = "bi-skip-end") {
            withTracks {
                playNext(it)
                toaster.show("Playing next")
            }
        },
        ContextMenuItem.action("Add to queue", icon = "bi-plus-lg") {
            withTracks {
                addToQueue(it)
                toaster.show("Added to queue")
            }
        },
    )

/**
 * Opens [menu], which has to be rendered outside of anything that scrolls by itself.
 *
 * @param isMoved whether the focus follows the button to another [place], where the browser takes it away.
 */
@Composable
internal fun MusicMenuButton(
    title: String,
    menu: ContextMenuState,
    place: Int = 0,
    isMoved: Boolean = false,
    items: () -> List<ContextMenuItem>,
) {
    var button by remember { mutableStateOf<HTMLElement?>(null) }
    LaunchedEffect(place) { if (isMoved) button?.focus() }
    Button({
        classes("as-iconbtn")
        attr("type", "button")
        attr("aria-label", "More options for $title")
        attr("aria-haspopup", "menu")
        attr("aria-expanded", menu.isOpenFrom(button).toString())
        ref {
            button = it
            onDispose { button = null }
        }
        onClick { event ->
            // Otherwise it counts as a click outside of the menu that is already open.
            event.stopPropagation()
            val element = button ?: return@onClick
            if (menu.isOpenFrom(element)) menu.close() else menu.openFrom(element, items())
        }
    }) { BiIcon("bi-three-dots") }
}
