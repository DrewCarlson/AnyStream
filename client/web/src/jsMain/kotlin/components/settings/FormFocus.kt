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

import js.objects.unsafeJso
import kotlinx.browser.document
import org.w3c.dom.Element
import org.w3c.dom.HTMLElement
import org.w3c.dom.asList

/** Rows, so that a place or an error can be found. */
internal const val ROW_ID = "data-row"

private const val CONTROLS = "input:not([type=hidden]):not(:disabled), select:not(:disabled), textarea:not(:disabled)"

/** For a field that gets the focus although others are above it, as they are filled in already. */
internal const val FIRST_CONTROL = "data-first-control"

internal fun HTMLElement.focusInPlace() {
    asDynamic().focus(unsafeJso<dynamic> { this.preventScroll = true })
}

private fun Element.findAll(selector: String): List<HTMLElement> = querySelectorAll(selector).asList().filterIsInstance<HTMLElement>()

/** With names that can have any character, for example the id of a setting. */
internal fun Element.findWith(
    attribute: String,
    value: String,
): HTMLElement? = findAll("[$attribute]").find { it.getAttribute(attribute) == value }

/** The first control, or what is chosen when that is an option. Null when there is only something to read. */
private fun Element.findFirstControl(): HTMLElement? {
    findAll("[$FIRST_CONTROL]").firstOrNull()?.let { return it }
    val first = findAll(CONTROLS).firstOrNull() ?: return null
    if (first.getAttribute("type") != "radio") return first
    val name = first.getAttribute("name")
    return findAll("input[type=radio]:checked").find { it.getAttribute("name") == name } ?: first
}

/** Never leads to a button, as the first one could close or delete something. */
internal fun Element.focusFirstControl() {
    (findFirstControl() ?: findAll("[tabindex='-1']").firstOrNull())?.focus()
}

/** Of a row. Without a field, what changes the value. The row itself when all of it is a button or link. */
internal fun HTMLElement.findRowControl(): HTMLElement? =
    findFirstControl()
        ?: takeIf { tagName == "BUTTON" || tagName == "A" }
        ?: findAll(".as-setting-control button:not(:disabled)").firstOrNull()

internal fun Element.focusRow(id: String) {
    val row = findWith(ROW_ID, id) ?: return
    row.scrollToCenter()
    row.findRowControl()?.focusInPlace()
}

internal fun Element.scrollToCenter() {
    asDynamic().scrollIntoView(unsafeJso<dynamic> { this.block = "center" })
}

internal val hasLostFocus: Boolean
    get() = document.activeElement.let { it == null || it == document.body || it.tagName == "DIALOG" }
