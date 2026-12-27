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
package anystream.components.settings

import kotlinx.browser.document
import org.w3c.dom.EventInit
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.HTMLSelectElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.FocusEvent
import org.w3c.dom.events.FocusEventInit
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.events.KeyboardEventInit

internal fun HTMLElement.enter(text: String) {
    if (this is HTMLInputElement) value = text else asDynamic().value = text
    dispatchEvent(Event("input", EventInit(bubbles = true)))
}

internal fun HTMLElement.choose(value: String) {
    (this as HTMLSelectElement).value = value
    dispatchEvent(Event("change", EventInit(bubbles = true)))
}

/** @return false when somebody has used the key. */
internal fun HTMLElement.press(key: String): Boolean =
    dispatchEvent(KeyboardEvent("keydown", KeyboardEventInit(key = key, bubbles = true, cancelable = true)))

/** With the event that a window behind others doesn't get. */
internal fun HTMLElement.takeFocus() {
    val former = document.activeElement
    focus()
    if (!document.hasFocus()) former?.dispatchEvent(FocusEvent("focusout", FocusEventInit(relatedTarget = this, bubbles = true)))
}
