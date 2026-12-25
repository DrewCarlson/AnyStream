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
package anystream.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import anystream.ui.util.isCanceled

internal const val MENU_LABEL = "More options"

/** The menu key of keyboards on a desktop, which [Key.Menu] doesn't cover there. */
private val ContextMenuKey = Key(keyCode = (1L shl 32) or 525L)

/**
 * Opens a menu with a right click, the menu key and from the actions of screen readers. Belongs in front of what makes it clickable,
 * which has to handle the long press itself.
 */
internal fun Modifier.opensMenu(onOpen: (() -> Unit)?): Modifier {
    if (onOpen == null) return this
    return onMenuKey(onOpen).onRightClick(onOpen).semantics {
        customActions = listOf(
            CustomAccessibilityAction(MENU_LABEL) {
                onOpen()
                true
            },
        )
    }
}

internal fun Modifier.onMenuKey(onPress: () -> Unit): Modifier =
    onKeyEvent { event ->
        // The menu that opens would get the release.
        if (event.opensMenu && event.type == KeyEventType.KeyUp && !event.isCanceled) onPress()
        event.opensMenu
    }

internal fun Modifier.onRightClick(onClick: () -> Unit): Modifier =
    pointerInput(onClick) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent()
                if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) onClick()
            }
        }
    }

private val KeyEvent.opensMenu: Boolean
    get() = key == Key.Menu || key == ContextMenuKey || (key == Key.F10 && isShiftPressed)
