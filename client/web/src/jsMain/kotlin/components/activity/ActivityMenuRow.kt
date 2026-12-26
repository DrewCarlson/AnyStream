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
import anystream.client.util.attentionText
import anystream.client.util.mainTask
import anystream.client.util.shortTitle
import anystream.client.util.statusText
import anystream.client.util.summary
import anystream.components.CardLink
import anystream.components.LocalMobileNavigation
import anystream.models.api.ActivitySnapshot
import anystream.models.api.ActivityState
import anystream.util.tooltip
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.HTMLElement
import kotlin.math.roundToInt
import kotlin.time.Instant

/**
 * What the row in the menu says.
 *
 * @property icon Takes the place of the ring when nothing is running.
 * @property progress From 0 to 1, null while it isn't known.
 * @property problems Only while there are new ones.
 */
internal data class ActivityMenuText(
    val title: String,
    val detail: String? = null,
    val icon: String? = null,
    val progress: Float? = null,
    val problems: String? = null,
) {
    /** Without numbers that change all the time, as screen readers read each change while the row has the focus. */
    val label: String get() = listOfNotNull("Activity: $title", problems.takeIf { it != title }).joinToString()
}

/** Null when nothing is going on. */
internal fun ActivitySnapshot.menuText(
    hasNewProblems: Boolean,
    formatTime: (Instant) -> String = Instant::toPlannedTime,
): ActivityMenuText? {
    val problems = if (hasNewProblems) attentionText(attentionCount) else null
    val main = mainTask() ?: return problems?.let { ActivityMenuText(it, icon = "bi-exclamation-circle", problems = it) }
    // There is no room for the time that is left.
    val status = main.copy(secondsLeft = null).statusText(formatTime)
    val text = when (main.state) {
        ActivityState.DONE -> {
            ActivityMenuText(main.shortTitle, status, icon = "bi-check2-circle")
        }

        ActivityState.WAITING -> {
            val waiting = tasks.count { it.state == ActivityState.WAITING }
            ActivityMenuText(if (waiting == 1) main.shortTitle else "$waiting tasks waiting", status, icon = "bi-pause-circle")
        }

        ActivityState.RUNNING, null -> {
            val progress = main.progress
            val isOnlyOne = tasks.count { it.state == ActivityState.RUNNING || it.state == null } == 1
            val percent = progress?.let { "${(it * 100).toInt()}%" }
            ActivityMenuText(
                title = if (isOnlyOne) main.shortTitle else summary() ?: main.shortTitle,
                detail = if (isOnlyOne) status else listOfNotNull(main.shortTitle, percent).joinToString(" · "),
                progress = progress,
            )
        }
    }
    return text.copy(problems = problems)
}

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
    val text = snapshot.menuText(SeenProblems.hasNew(snapshot))
        // The panel stays until it is closed, even when everything was done in the meantime.
        ?: if (isOpen) ActivityMenuText("Up to date", icon = "bi-check2-circle") else return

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
    }) { if (text.icon == null) ProgressRing(text.progress) else BiIcon(text.icon) }
    if (!isExpanded) return
    Div({ classes("as-activity-row-text") }) {
        Div { Text(text.title) }
        val problems = text.problems?.takeIf { it != text.title }
        val detail = problems ?: text.detail
        if (detail != null) {
            Div({
                classes("as-activity-row-detail")
                if (problems != null) classes("as-text-warning")
            }) { Text(detail) }
        }
    }
    BiIcon("bi-chevron-right")
}

@Composable
private fun ProgressRing(progress: Float?) {
    Span({
        classes("as-activity-ring")
        if (progress == null) classes("is-indeterminate")
        style { property("--as-progress", "${((progress ?: 0.3f) * 100).roundToInt()}%") }
    })
}
