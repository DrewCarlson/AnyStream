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
package anystream.screens

import androidx.compose.runtime.Composable
import anystream.components.Dialog
import anystream.util.PLAYER_KEYS
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul

/** The shortcuts of the player, which "?" opens and closes. */
@Composable
internal fun PlayerKeysDialog(onClose: () -> Unit) {
    // The other keys are for the player behind it.
    Div({
        onKeyDown { event ->
            event.stopPropagation()
            if (event.key == "?") onClose()
        }
    }) {
        Dialog("Keyboard shortcuts", onClose) {
            Ul({ classes("as-player-keys") }) {
                PLAYER_KEYS.forEach { (action, keys) ->
                    Li {
                        Span { Text(action) }
                        Span({ classes("as-player-key-list") }) { keys.forEach { Span({ classes("as-player-key") }) { Text(it) } } }
                    }
                }
            }
            Div({ classes("as-dialog-actions") }) {
                Button({
                    classes("as-btn-secondary")
                    attr("type", "button")
                    onClick { onClose() }
                }) { Text("Close") }
            }
        }
    }
}
