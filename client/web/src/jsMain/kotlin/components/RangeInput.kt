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
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.builders.InputAttrsScope
import org.jetbrains.compose.web.dom.Input
import org.w3c.dom.HTMLInputElement

/** @param valueText what screen readers say for the value. */
@Composable
internal fun RangeInput(
    valueText: String,
    attrs: InputAttrsScope<Number?>.() -> Unit,
) {
    var input by remember { mutableStateOf<HTMLInputElement?>(null) }
    Input(InputType.Range) {
        attrs()
        ref {
            input = it
            onDispose { input = null }
        }
    }
    // Compose removes all attributes when one changes, and without its type the input is no longer dragged.
    SideEffect { input?.setAttribute("aria-valuetext", valueText) }
}
