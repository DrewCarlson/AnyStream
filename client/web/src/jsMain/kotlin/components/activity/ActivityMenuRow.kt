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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.CardLink
import anystream.components.LocalMobileNavigation
import anystream.models.api.ActivitySnapshot
import anystream.presentation.server.ActivityIcon
import anystream.presentation.server.ActivityMenuText
import anystream.presentation.server.ActivityText
import anystream.presentation.server.menuText
import anystream.util.tooltip
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.HTMLElement

/** The only place outside of the settings that shows what the server does. Nothing appears while it is idle. */
@Composable
internal fun ActivityMenuRow(
    snapshot: ActivitySnapshot,
    isExpanded: Boolean,
) {
    val navigation = LocalMobileNavigation.current
    val isNarrow = navigation?.mobile == true
    var isOpen by remember { mutableStateOf(false) }
    var opener by remember { mutableStateOf<HTMLElement?>(null) }
    LaunchedEffect(isNarrow) { isOpen = false }
    val text = snapshot.menuText(SeenProblems.hasNew(snapshot)) { it.toPlannedTime() }
        // The panel stays until it is closed, even when everything was done in the meantime.
        ?: if (isOpen) ActivityMenuText(ActivityText.IDLE, icon = ActivityIcon.DONE) else return

    if (isNarrow) {
        CardLink(ACTIVITY_PAGE, {
            classes("as-activity-row")
            attr("aria-label", text.label)
        }, afterClick = { navigation.open = false }) { MenuRowContent(text, isExpanded = true) }
        return
    }
    // A tooltip is only added to a new element.
    key(isExpanded) {
        Button({
            classes("as-activity-row")
            type(ButtonType.Button)
            if (isExpanded) attr("aria-label", text.label) else tooltip(text.label, "right")
            attr("aria-haspopup", "dialog")
            attr("aria-expanded", isOpen.toString())
            onClick { event ->
                opener = event.currentTarget as HTMLElement
                isOpen = !isOpen
            }
        }) { MenuRowContent(text, isExpanded) }
    }
    if (isOpen) {
        ActivityPanel(snapshot) { givesFocusBack ->
            isOpen = false
            if (givesFocusBack) opener?.focus()
        }
    }
}

@Composable
private fun MenuRowContent(
    text: ActivityMenuText,
    isExpanded: Boolean,
) {
    Span({
        classes("as-activity-indicator")
        if (text.problems != null) classes("has-problems")
    }) { text.icon?.let { BiIcon(it.icon) } ?: ProgressRing(text.progress) }
    if (!isExpanded) return
    Div({ classes("as-activity-row-text") }) {
        Div { Text(text.title) }
        text.shownDetail?.let { detail ->
            Div({
                classes("as-activity-row-detail")
                if (detail == text.problems) classes("as-text-warning")
            }) { Text(detail) }
        }
    }
    BiIcon("bi-chevron-right")
}
