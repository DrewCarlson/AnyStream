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
import org.jetbrains.compose.web.attributes.AttrsScope
import org.w3c.dom.Element
import kotlin.js.json

/**
 * Shows the `aria-label` of an element, which is [label] unless it is set again, while the mouse is over it or the keyboard moved to it.
 * With a [text] it shows that instead, for labels that are too long.
 */
fun <TElement : Element> AttrsScope<TElement>.tooltip(
    label: String,
    placement: String = "top",
    text: String? = null,
) {
    attr("aria-label", label)
    ref { element ->
        val options = json(
            // Asked every time, because the label can change.
            "title" to {
                // It would cover what the element has opened.
                if (element.getAttribute("aria-expanded") == "true") "" else text ?: element.getAttribute("aria-label").orEmpty()
            },
            "placement" to placement,
            "trigger" to "hover",
            // An open dialog covers everything outside of it.
            "container" to (element.closest("dialog") ?: document.body),
        )
        val tooltip = Tooltip.getOrCreateInstance(element, options)
        element.addEventListener("click", { tooltip.hide() })
        // Created now, as it has to hear the key before the focus moves.
        val keyboard = KeyboardFocus
        element.addEventListener("focusin", { if (keyboard.isMoving) tooltip.show() })
        element.addEventListener("focusout", { tooltip.hide() })
        onDispose {
            // While it fades in or out, it still needs what disposing it removes.
            if (element.hasAttribute("aria-describedby")) {
                element.addEventListener("hidden.bs.tooltip", { tooltip.dispose() })
                tooltip.hide()
            } else {
                tooltip.dispose()
            }
        }
    }
}
