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
package anystream.ui.forms

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.window.Dialog
import anystream.ui.platform.formDialogProperties
import anystream.ui.theme.colors
import anystream.ui.util.ComposePlatform
import anystream.ui.util.ListFocus
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.ScreenFocus
import anystream.ui.util.composePlatform

/**
 * Around something to choose from, which looks like a [FormFrame] but has no main button. What it contains scrolls by itself, so it can
 * be a lazy list. Its elements keep the focus with [anystream.ui.util.keepsFocus].
 */
@Composable
internal fun ListFrame(
    place: FramePlace,
    title: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val focus = remember { ScreenFocus() }
    val usesKeys = LocalKeyFocus.current.isShown || composePlatform == ComposePlatform.DESKTOP
    val elements = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = onClose, properties = formDialogProperties()) {
        LaunchedEffect(hasFocus, usesKeys) {
            if (hasFocus || !usesKeys) return@LaunchedEffect
            // No key would arrive without it. Lists add their elements while they are measured.
            withFrameNanos {}
            withFrameNanos {}
            // What had it can be gone, like a button that was pressed.
            if (!focus.restore()) elements.requestFocus(FocusDirection.Enter)
        }
        CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
            FrameSurface(place, title, canPull = true, onOutside = onClose, modifier) {
                FrameHeader(title, hasBack = false, onPress = onClose)
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth()
                        .focusRequester(elements)
                        .onFocusChanged { hasFocus = it.hasFocus }
                        .focusGroup(),
                ) { ListFocus(focus) { content() } }
            }
        }
    }
}
