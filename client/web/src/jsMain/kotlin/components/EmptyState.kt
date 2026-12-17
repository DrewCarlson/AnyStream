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
import anystream.components.activity.BiIcon
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Text

data class EmptyAction(
    val label: String,
    val icon: String? = null,
    val onClick: () -> Unit,
)

/** Says why there is nothing, and with [action] what to do about it, if the user is allowed to. */
@Composable
fun EmptyState(
    icon: String,
    title: String,
    body: String? = null,
    action: EmptyAction? = null,
) {
    Div({ classes("as-empty-state") }) {
        BiIcon(icon)
        H2 { Text(title) }
        if (body != null) P { Text(body) }
        if (action != null) {
            Button({
                classes("as-btn-primary")
                type(ButtonType.Button)
                onClick { action.onClick() }
            }) {
                if (action.icon != null) BiIcon(action.icon)
                Text(action.label)
            }
        }
    }
}

/** Says what didn't work ("Couldn't load this library"). [onRetry] is null when trying again can't help. */
@Composable
internal fun ErrorState(
    title: String,
    body: String? = "Check your connection and try again.",
    onRetry: (() -> Unit)?,
) {
    Div({
        classes("as-empty-state")
        attr("role", "alert")
    }) {
        BiIcon("bi-exclamation-circle")
        H2 { Text(title) }
        if (body != null) P { Text(body) }
        if (onRetry != null) {
            Button({
                classes("as-btn-secondary")
                type(ButtonType.Button)
                onClick { onRetry() }
            }) { Text("Try again") }
        }
    }
}

/** Below a list of which a part couldn't be loaded. */
@Composable
internal fun ErrorBar(
    message: String,
    onRetry: () -> Unit,
) {
    Div({
        classes("as-error-bar")
        attr("role", "alert")
    }) {
        Text(message)
        Button({
            classes("as-btn-ghost")
            type(ButtonType.Button)
            onClick { onRetry() }
        }) { Text("Try again") }
    }
}
