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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.browser.document
import org.jetbrains.compose.web.dom.AttrBuilderContext
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.ElementBuilder
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.TagElement
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.KeyboardEvent

private val dialogBuilder = ElementBuilder.createBuilder<HTMLElement>("dialog")

@Composable
fun Dialog(
    title: String,
    onClose: () -> Unit,
    content: @Composable () -> Unit,
) {
    DialogFrame(title, onClose) {
        Div({ classes("as-dialog-content") }) {
            H2 { Text(title) }
            content()
        }
    }
}

/** What didn't work, read aloud when it appears. */
@Composable
internal fun DialogError(message: String) {
    P({
        classes("as-dialog-error")
        attr("role", "alert")
    }) { Text(message) }
}

/** Keeps the keyboard inside until it is closed, also with Escape or a click next to it. The browser does most of it. */
@Composable
fun DialogFrame(
    title: String,
    onClose: () -> Unit,
    attrs: AttrBuilderContext<HTMLElement> = {},
    content: @Composable () -> Unit,
) {
    val toaster = LocalToaster.current
    val currentOnClose by rememberUpdatedState(onClose)
    var isPressedOutside by remember { mutableStateOf(false) }
    val id = remember { Any() }
    DisposableEffect(toaster) {
        toaster.dialogs += id
        onDispose { toaster.dialogs -= id }
    }
    TagElement(
        elementBuilder = dialogBuilder,
        applyAttrs = {
            classes("as-modal", "as-dialog")
            // Selecting text with the mouse can end outside, which is also a click there.
            onMouseDown { isPressedOutside = it.target == it.currentTarget }
            onClick { if (isPressedOutside && it.target == it.currentTarget) currentOnClose() }
            ref { element ->
                val opener = document.activeElement as? HTMLElement
                element.addEventListener("cancel", { event ->
                    event.preventDefault()
                    currentOnClose()
                })
                // Some browsers close it at the second Escape without asking anybody, unless the key itself is handled.
                element.addEventListener("keydown", { event ->
                    if ((event as? KeyboardEvent)?.key != "Escape" || event.defaultPrevented) return@addEventListener
                    event.preventDefault()
                    // A menu closes itself first.
                    if (element.querySelector("[role=menu]") == null) currentOnClose()
                })
                element.addEventListener("close", {
                    if (element.isConnected) {
                        element.asDynamic().showModal()
                        currentOnClose()
                    }
                })
                element.asDynamic().showModal()
                onDispose {
                    if (opener?.isConnected == true && opener != document.body) {
                        opener.focus()
                    } else {
                        // It is gone, like the row of what was deleted.
                        focusPage()
                    }
                }
            }
            attrs()
        },
    ) {
        // Not in the attributes above: a change of them removes all others first, also the one that keeps the dialog open.
        DisposableEffect(title) {
            scopeElement.setAttribute("aria-label", title)
            onDispose { }
        }
        content()
        if (toaster.dialogs.lastOrNull() === id) ToastStack(toaster)
    }
}
