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
package anystream.components.activity

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import anystream.client.util.attentionText
import anystream.components.CardLink
import anystream.components.EscapeEffect
import anystream.components.IconButton
import anystream.models.api.ActivitySnapshot
import anystream.util.ExternalClickMask
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Text

/**
 * All tasks, next to the menu.
 *
 * @param onClose Whether the focus belongs back to what opened the panel, which it doesn't after a click elsewhere.
 */
@Composable
internal fun ActivityPanel(
    snapshot: ActivitySnapshot,
    onClose: (givesFocusBack: Boolean) -> Unit,
) {
    val currentOnClose by rememberUpdatedState(onClose)
    EscapeEffect { onClose(true) }
    Div({
        classes("as-activity-panel")
        attr("role", "dialog")
        attr("aria-label", "Activity")
        attr("tabindex", "-1")
        ref { element ->
            element.focus()
            val clickMask = ExternalClickMask(element) { currentOnClose(false) }
            clickMask.attachListener()
            onDispose { clickMask.detachListener() }
        }
    }) {
        Div({ classes("as-activity-panel-header") }) {
            H2 { Text("Activity") }
            IconButton("bi-x-lg", "Close") { onClose(true) }
        }
        Div({ classes("as-activity-panel-content") }) {
            if (snapshot.attentionCount > 0) {
                Div({ classes("as-activity-item") }) {
                    BiIcon("bi-exclamation-circle", listOf("as-text-warning"))
                    Div({ classes("as-activity-item-text") }) { Text(attentionText(snapshot.attentionCount)) }
                    CardLink(ACTIVITY_PAGE, { classes("as-btn-secondary") }, afterClick = { onClose(false) }) { Text("Review") }
                }
            }
            if (snapshot.tasks.isNotEmpty()) {
                ActivityTaskList(snapshot.tasks, "Tasks")
            } else if (snapshot.attentionCount == 0) {
                P({ classes("as-activity-quiet") }) { Text("Everything is up to date") }
            }
        }
        CardLink(ACTIVITY_PAGE, { classes("as-activity-panel-footer") }, afterClick = { onClose(false) }) {
            Text("Show all activity")
            BiIcon("bi-chevron-right")
        }
    }
}
