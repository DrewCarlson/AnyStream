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
package anystream.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.browser.document
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent

/** @param inFront selects what Escape closes first, like every menu and dialog. */
@Composable
internal fun EscapeEffect(
    inFront: String? = null,
    onEscape: () -> Unit,
) {
    val currentOnEscape by rememberUpdatedState(onEscape)
    DisposableEffect(inFront) {
        val closedFirst = listOfNotNull("[role=menu]", "dialog[open]", inFront).joinToString()
        val onKeyDown = { event: Event ->
            if ((event as? KeyboardEvent)?.key == "Escape" && !event.defaultPrevented && document.querySelector(closedFirst) == null) {
                currentOnEscape()
            }
        }
        document.addEventListener("keydown", onKeyDown)
        onDispose { document.removeEventListener("keydown", onKeyDown) }
    }
}
