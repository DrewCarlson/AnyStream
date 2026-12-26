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

import androidx.compose.runtime.*
import anystream.components.activity.BiIcon
import anystream.libs.PopperElement
import anystream.libs.popperFixedPosition
import anystream.libs.popperOptions
import anystream.util.ExternalClickMask
import kotlinx.browser.document
import org.jetbrains.compose.web.attributes.AttrsScope
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLDivElement
import org.w3c.dom.HTMLElement
import org.w3c.dom.asList
import org.w3c.dom.events.KeyboardEvent

/**
 * A single menu entry. Use the convenience factories below to build lists:
 *   - [ContextMenuItem.header]
 *   - [ContextMenuItem.divider]
 *   - [ContextMenuItem.action]
 *   - [ContextMenuItem.link]
 */
sealed class ContextMenuItem {
    data class Header(
        val text: String,
    ) : ContextMenuItem()

    data object Divider : ContextMenuItem()

    data class Action(
        val label: String,
        val icon: String? = null,
        val shortcut: String? = null,
        val tone: Tone = Tone.Default,
        val disabled: Boolean = false,
        val onClick: (() -> Unit)? = null,
    ) : ContextMenuItem() {
        enum class Tone { Default, Danger }
    }

    data class Link(
        val label: String,
        val url: String,
        val icon: String?,
        val opensNewTab: Boolean,
    ) : ContextMenuItem()

    companion object {
        fun header(text: String) = Header(text)

        val divider: ContextMenuItem get() = Divider

        fun action(
            label: String,
            icon: String? = null,
            shortcut: String? = null,
            danger: Boolean = false,
            disabled: Boolean = false,
            onClick: (() -> Unit)? = null,
        ) = Action(
            label = label,
            icon = icon,
            shortcut = shortcut,
            tone = if (danger) Action.Tone.Danger else Action.Tone.Default,
            disabled = disabled || onClick == null,
            onClick = onClick,
        )

        /** For an address outside of this app. */
        fun link(
            label: String,
            url: String,
            icon: String? = null,
            opensNewTab: Boolean = true,
        ) = Link(label, url, icon, opensNewTab)
    }
}

/** Puts a divider between the groups that have entries. */
internal fun List<List<ContextMenuItem>>.joinGroups(): List<ContextMenuItem> =
    filter { it.isNotEmpty() }.flatMapIndexed { index, group ->
        if (index == 0) group else listOf(ContextMenuItem.divider) + group
    }

/**
 * State holder for a floating context menu. Open via [openAt] (mouse position)
 * or [openFrom] (anchored to an element). Render once via [Render] near the
 * trigger.
 */
class ContextMenuState {
    private var anchor by mutableStateOf<Anchor?>(null)
    private var items by mutableStateOf<List<ContextMenuItem>>(emptyList())

    val isOpen: Boolean get() = anchor != null

    fun isOpenFrom(element: HTMLElement?): Boolean = element != null && (anchor as? Anchor.Element)?.element == element

    fun openAt(
        clientX: Int,
        clientY: Int,
        items: List<ContextMenuItem>,
    ) {
        this.items = items
        anchor = Anchor.Pointer(clientX, clientY)
    }

    fun openFrom(
        element: HTMLElement,
        items: List<ContextMenuItem>,
    ) {
        this.items = items
        anchor = Anchor.Element(element)
    }

    fun close() {
        anchor = null
        items = emptyList()
    }

    @Composable
    fun Render() {
        val currentAnchor = anchor ?: return
        key(currentAnchor) {
            ContextMenuPopup(
                anchor = currentAnchor,
                items = items,
                onClose = ::close,
            )
        }
    }

    sealed class Anchor {
        data class Pointer(
            val x: Int,
            val y: Int,
        ) : Anchor()

        data class Element(
            val element: HTMLElement,
        ) : Anchor()
    }
}

@Composable
fun rememberContextMenuState(): ContextMenuState = remember { ContextMenuState() }

@Composable
private fun ContextMenuPopup(
    anchor: ContextMenuState.Anchor,
    items: List<ContextMenuItem>,
    onClose: () -> Unit,
) {
    // Closing removes the focused entry, which would send the keyboard back to the top of the page.
    val opener = remember {
        (anchor as? ContextMenuState.Anchor.Element)?.element ?: document.activeElement as? HTMLElement
    }

    fun close() {
        val hadFocus = document.activeElement?.closest("[role=menu]") != null
        onClose()
        if (hadFocus) opener?.focusInPlace()
    }

    // Close on Escape / window blur / resize.
    DisposableEffect(Unit) {
        val keyHandler: (org.w3c.dom.events.Event) -> Unit = { ev ->
            if ((ev as? KeyboardEvent)?.key == "Escape") close()
        }
        val blurHandler: (org.w3c.dom.events.Event) -> Unit = { onClose() }
        document.addEventListener("keydown", keyHandler)
        kotlinx.browser.window.addEventListener("blur", blurHandler)
        kotlinx.browser.window.addEventListener("resize", blurHandler)
        onDispose {
            document.removeEventListener("keydown", keyHandler)
            kotlinx.browser.window.removeEventListener("blur", blurHandler)
            kotlinx.browser.window.removeEventListener("resize", blurHandler)
        }
    }

    val popperAttrs: (AttrsScope<HTMLDivElement>.() -> Unit) = {
        style { property("z-index", 9999) }
    }

    when (anchor) {
        is ContextMenuState.Anchor.Pointer -> {
            val virtualElement = remember(anchor) {
                popperFixedPosition(anchor.x, anchor.y)
            }
            PopperElement(
                virtualElement,
                popperOptions(placement = "bottom-start"),
                attrs = popperAttrs,
            ) { MenuBody(items, ::close) }
        }

        is ContextMenuState.Anchor.Element -> {
            PopperElement(
                anchor.element,
                popperOptions(placement = "bottom-end"),
                attrs = popperAttrs,
            ) { MenuBody(items, ::close) }
        }
    }
}

@Composable
private fun MenuBody(
    items: List<ContextMenuItem>,
    onClose: () -> Unit,
) {
    var clickMask by remember { mutableStateOf<ExternalClickMask?>(null) }
    Div({
        classes("as-context-menu")
        attr("role", "menu")
        onKeyDown { event ->
            val entries = (event.currentTarget as HTMLElement).entries()
            if (entries.isEmpty()) return@onKeyDown
            val current = entries.indexOf(document.activeElement)
            val target = when (event.key) {
                "ArrowDown" -> (current + 1) % entries.size
                "ArrowUp" -> (current - 1 + entries.size) % entries.size
                "Home" -> 0
                "End" -> entries.lastIndex
                "Tab" -> return@onKeyDown onClose()
                else -> return@onKeyDown
            }
            event.preventDefault()
            entries.getOrNull(target)?.focus()
        }
        ref { element ->
            // Popper hasn't moved the menu yet, scrolling to it would make the page jump.
            element.entries().firstOrNull()?.focusInPlace()
            clickMask = ExternalClickMask(element) { remove ->
                onClose()
                remove()
            }
            clickMask?.attachListener()
            onDispose {
                clickMask?.detachListener()
                clickMask = null
            }
        }
    }) {
        items.forEach { item ->
            when (item) {
                ContextMenuItem.Divider -> Div({
                    classes("as-context-menu-divider")
                    attr("role", "separator")
                })

                is ContextMenuItem.Header -> Div({
                    classes("as-context-menu-header")
                    attr("role", "presentation")
                }) {
                    Text(item.text)
                }

                is ContextMenuItem.Link -> ContextMenuLink(item, onClose)

                is ContextMenuItem.Action -> ContextMenuActionButton(item, onClose)
            }
        }
    }
}

private fun HTMLElement.focusInPlace() {
    asDynamic().focus(js("{ preventScroll: true }"))
}

private fun HTMLElement.entries(): List<HTMLElement> =
    querySelectorAll("[role=menuitem]:not([disabled])").asList().filterIsInstance<HTMLElement>()

@Composable
private fun ContextMenuActionButton(
    action: ContextMenuItem.Action,
    onClose: () -> Unit,
) {
    Button(attrs = {
        classes("as-context-menu-item")
        attr("type", "button")
        attr("role", "menuitem")
        attr("tabindex", "-1")
        if (action.tone == ContextMenuItem.Action.Tone.Danger) classes("danger")
        if (action.disabled) {
            classes("disabled")
            attr("disabled", "true")
        }
        onClick { event ->
            event.stopPropagation()
            if (!action.disabled) {
                action.onClick?.invoke()
                onClose()
            }
        }
    }) {
        ContextMenuLabel(action.label, action.icon)
        if (action.shortcut != null) {
            Span({ classes("as-context-menu-shortcut") }) { Text(action.shortcut) }
        }
    }
}

@Composable
private fun ContextMenuLink(
    link: ContextMenuItem.Link,
    onClose: () -> Unit,
) {
    A(link.url, {
        classes("as-context-menu-item")
        attr("role", "menuitem")
        attr("tabindex", "-1")
        if (link.opensNewTab) {
            attr("target", "_blank")
            attr("rel", "noopener noreferrer")
            attr("aria-label", "${link.label}, opens in a new tab")
        }
        onClick { onClose() }
    }) { ContextMenuLabel(link.label, link.icon) }
}

@Composable
private fun ContextMenuLabel(
    label: String,
    icon: String?,
) {
    if (icon != null) BiIcon(icon, listOf("as-context-menu-icon"))
    Span({ classes("as-context-menu-label") }) { Text(label) }
}
