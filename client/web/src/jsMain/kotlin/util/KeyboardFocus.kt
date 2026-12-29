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
package anystream.util

import kotlinx.browser.document
import org.w3c.dom.events.KeyboardEvent

private val FOCUS_KEYS = setOf("Tab", "ArrowUp", "ArrowDown", "ArrowLeft", "ArrowRight", "Home", "End")

/** Tells the focus that somebody moves with the keyboard from one that returns to a button, for example when a dialog closes. */
internal object KeyboardFocus {
    /** While the key is held that moves it. */
    var isMoving = false
        private set

    init {
        document.addEventListener("keydown", { isMoving = (it as? KeyboardEvent)?.key in FOCUS_KEYS }, true)
        listOf("keyup", "pointerdown").forEach { event -> document.addEventListener(event, { isMoving = false }, true) }
    }
}
