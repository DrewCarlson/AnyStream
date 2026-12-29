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
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import anystream.LocalAnyStreamClient
import anystream.client.util.statusText
import anystream.client.util.title
import anystream.components.CardLink
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import anystream.presentation.server.ActivityCardModel
import anystream.presentation.server.ActivityIcon
import anystream.presentation.server.ActivityText
import anystream.presentation.server.activityCard
import anystream.presentation.server.finishedAgo
import anystream.presentation.server.rememberCurrentText
import anystream.presentation.server.rememberNow
import anystream.screens.settings.taskAddress
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import kotlin.math.roundToInt
import kotlin.random.Random

internal val ActivityIcon.icon: String
    get() = when (this) {
        ActivityIcon.WAITING -> "bi-pause-circle"
        ActivityIcon.DONE -> "bi-check2-circle"
        ActivityIcon.ATTENTION -> "bi-exclamation-circle"
    }

/** A group of the overview with a short [summary] next to its title. */
@Composable
internal fun CardGroup(
    title: String,
    summary: String? = null,
    actions: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    val titleId = remember { "card-${Random.nextInt(Int.MAX_VALUE)}" }
    Section({
        classes("as-settings-group")
        attr("aria-labelledby", titleId)
    }) {
        Div({ classes("as-card-group-header") }) {
            H3({ id(titleId) }) { Text(title) }
            if (summary != null) Span { Text(summary) }
            actions()
        }
        content()
    }
}

/** What the server does, in short. Each row leads to everything about it. */
@Composable
internal fun ActivityCard() {
    activityCard(LocalAnyStreamClient.current)?.let { ActivityCard(it) }
}

@Composable
internal fun ActivityCard(card: ActivityCardModel) {
    CardGroup(
        title = ActivityText.TITLE,
        summary = card.summary,
        actions = {
            CardLink(ACTIVITY_PAGE, {
                classes("as-activity-more")
                attr("aria-label", "Show all activity")
            }) {
                Text(ActivityText.SHOW_ALL)
                BiIcon("bi-chevron-right")
            }
        },
    ) { Div({ classes("as-activity-card") }) { CardRows(card) } }
}

@Composable
private fun CardRows(card: ActivityCardModel) {
    card.attention?.let { attention ->
        CardRow(ActivityIcon.ATTENTION, attention, card.attentionReason) {
            Span({ classes("as-btn-ghost") }) { Text(ActivityText.REVIEW) }
        }
    }
    card.tasks.forEach { task -> key(task.id) { TaskRow(task) } }
    card.moreLabel?.let { more ->
        CardLink(ACTIVITY_PAGE, { classes("as-activity-card-row", "is-more") }) { Text(more) }
    }
    if (card.isQuiet) {
        val icon = if (card.snapshot.isPaused) ActivityIcon.WAITING else ActivityIcon.DONE
        CardRow(icon, card.quietTitle, card.quietDetail)
    }
    val last = card.last ?: return
    val now = rememberNow()
    Div({ classes("as-activity-card-row", "is-last") }) {
        Span({ classes("as-activity-indicator") }) { BiIcon("bi-clock-history") }
        Div({ classes("as-activity-item-text") }) {
            Div({ classes("as-activity-item-detail") }) { Text(ActivityText.LAST) }
            Div { Text(card.lastLabel.orEmpty()) }
        }
        Span({ classes("as-activity-item-detail", "text-nowrap") }) { Text(last.finishedAgo(now)) }
    }
}

@Composable
private fun CardRow(
    icon: ActivityIcon,
    title: String,
    detail: String? = null,
    address: String = ACTIVITY_PAGE,
    end: @Composable () -> Unit = {},
) {
    CardLink(address, { classes("as-activity-card-row", "is-${icon.name.lowercase()}") }) {
        Span({ classes("as-activity-indicator") }) { BiIcon(icon.icon) }
        Div({ classes("as-activity-item-text") }) {
            Div { Text(title) }
            if (detail != null) Div({ classes("as-activity-item-detail") }) { Text(detail) }
        }
        end()
    }
}

@Composable
private fun TaskRow(task: ActivityTask) {
    val status = task.statusText { it.toPlannedTime() }
    val address = if (task.hasItems) taskAddress(task.id) else ACTIVITY_PAGE
    val current = rememberCurrentText(task)
    when (task.state) {
        ActivityState.WAITING -> {
            CardRow(ActivityIcon.WAITING, task.title, status, address)
        }

        ActivityState.DONE -> {
            CardRow(ActivityIcon.DONE, task.title, status, address)
        }

        ActivityState.RUNNING, null -> {
            val progress = task.progress
            CardLink(address, { classes("as-activity-card-row") }) {
                Span({ classes("as-activity-indicator") }) { ProgressRing(progress) }
                Div({ classes("as-activity-item-text") }) {
                    Div { Text(task.title) }
                    if (current != null) Div({ classes("as-activity-item-detail", "text-truncate") }) { Text(current) }
                    if (status != null) Div({ classes("as-activity-item-detail") }) { Text(status) }
                    Div({
                        classes("as-activity-bar")
                        if (progress == null) classes("is-indeterminate")
                        attr("aria-hidden", "true")
                    }) { Div({ if (progress != null) style { property("transform", "scaleX($progress)") } }) }
                }
                if (progress != null) Span({ classes("as-activity-percent") }) { Text("${(progress * 100).toInt()}%") }
            }
        }
    }
}

/** The arc turns while it isn't known how much is done. */
@Composable
internal fun ProgressRing(progress: Float?) {
    Span({
        classes("as-activity-ring")
        if (progress == null) classes("is-indeterminate")
        style { property("--as-progress", "${((progress ?: 0.3f) * 100).roundToInt()}%") }
    })
}
