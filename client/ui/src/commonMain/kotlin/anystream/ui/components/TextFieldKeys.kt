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

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import anystream.ui.util.LocalKeyFocus
import anystream.ui.video.moveFocus

/**
 * Lets a remote control move past a text field with one line. On a TV the keyboard covers half of the screen, so the
 * field is read-only until OK is pressed.
 */
@Composable
internal fun TextFieldKeys(content: @Composable (modifier: Modifier, isReadOnly: Boolean) -> Unit) {
    val isTelevision = LocalKeyFocus.current.isTelevision
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val field = remember { FocusRequester() }
    var isEditing by remember { mutableStateOf(false) }
    // Otherwise a button inside of the field has the focus.
    var isFocused by remember { mutableStateOf(false) }
    val keys = Modifier
        .focusRequester(field)
        .onFocusChanged {
            isFocused = it.isFocused
            if (!it.isFocused) isEditing = false
        }.onPreviewKeyEvent { event ->
            when {
                event.type != KeyEventType.KeyDown -> {
                    false
                }

                !isFocused -> {
                    event.key == Key.DirectionLeft && focusManager.moveFocus(FocusDirection.Exit)
                }

                event.key == Key.DirectionUp || event.key == Key.DirectionDown -> {
                    focusManager.moveFocus(event)
                }

                !isTelevision -> {
                    false
                }

                event.key == Key.DirectionCenter || (event.key == Key.Enter && !isEditing) -> {
                    isEditing = true
                    keyboard?.show()
                    true
                }

                isEditing -> {
                    false
                }

                event.key == Key.DirectionRight -> {
                    focusManager.moveFocus(FocusDirection.Enter) || focusManager.moveFocus(event)
                }

                else -> {
                    focusManager.moveFocus(event)
                }
            }
        }
    val clicks = if (isTelevision) {
        Modifier
            .semantics {
                onClick {
                    field.requestFocus()
                    isEditing = true
                    true
                }
            }.pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    isEditing = true
                }
            }
    } else {
        Modifier
    }
    content(keys.then(clicks), isTelevision && !isEditing)
}
