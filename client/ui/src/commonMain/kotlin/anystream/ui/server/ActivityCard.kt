/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.ui.server

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.client.util.statusText
import anystream.client.util.title
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import anystream.presentation.server.ActivityCardModel
import anystream.presentation.server.ActivityIcon
import anystream.presentation.server.ActivityMenuText
import anystream.presentation.server.ActivityText
import anystream.presentation.server.finishedAgo
import anystream.presentation.server.rememberCurrentText
import anystream.presentation.server.rememberNow
import anystream.ui.settings.ICON_LINE
import anystream.ui.settings.pages.settingRowHeight
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.prefersReducedMotion
import anystream.ui.util.rememberClockTime

internal val WarningColor = Color(0xFFFFB347)
internal val DoneColor = Color(0xFF92D3B5)
private val INDICATOR_SIZE = 22.dp
private val CARD_ROW_HEIGHT = 60.dp

/** Of a ring that turns, or doesn't for those who want less motion. */
private const val UNKNOWN_PROGRESS = 0.3f

/** What the server does, in short. A task leads to its details, everything else to the page with all of it. */
@Composable
internal fun ActivityCard(
    model: ActivityCardModel,
    onClick: () -> Unit,
    onTaskClick: (ActivityTask) -> Unit,
    modifier: Modifier = Modifier,
    isFirst: Boolean = false,
) {
    val clockTime = rememberClockTime()
    CardSection(ActivityText.TITLE, model.summary, modifier) {
        Column(Modifier.fillMaxWidth().clip(Corners.medium).background(MaterialTheme.colorScheme.surfaceContainer)) {
            model.tasks.forEachIndexed { index, task ->
                key(task.id) {
                    CardPart(
                        spokenText = model.spokenText(task, clockTime),
                        clickLabel = "Show details",
                        onClick = { onTaskClick(task) },
                        isFirst = isFirst && index == 0,
                    ) { TaskRow(task) }
                }
            }
            CardPart(model.spokenText, "Show all activity", onClick, isFirst = isFirst && model.tasks.isEmpty()) { CardRows(model) }
        }
    }
}

@Composable
private fun CardPart(
    spokenText: String,
    clickLabel: String,
    onClick: () -> Unit,
    isFirst: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .keepsFocus(isFirst)
            .focusShape(Corners.medium)
            .clickable(onClickLabel = clickLabel, role = Role.Button, onClick = onClick),
    ) { Column(Modifier.clearAndSetSemantics { contentDescription = spokenText }, content = content) }
}

@Composable
private fun ColumnScope.CardRows(model: ActivityCardModel) {
    model.attention?.let { attention ->
        CardRow(attention, model.attentionReason, indicator = { StateIcon(ActivityIcon.ATTENTION) }) {
            Text(ActivityText.REVIEW, style = MaterialTheme.typography.titleSmall)
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    val more = model.moreLabel ?: ActivityText.SHOW_ALL.takeIf { model.tasks.isNotEmpty() && model.attention == null && model.last == null }
    more?.let { QuietText(it, Modifier.padding(start = Space.m + INDICATOR_SIZE + Space.m, top = Space.s, bottom = Space.s)) }
    if (model.isQuiet) {
        CardRow(
            title = model.quietTitle,
            detail = model.quietDetail,
            indicator = {
                when {
                    model.snapshot.isPaused -> StateIcon(ActivityIcon.WAITING)

                    // Something else is not all right.
                    model.needsAttention -> Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        modifier = Modifier.size(INDICATOR_SIZE),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    else -> StateIcon(ActivityIcon.DONE)
                }
            },
        )
    }
    val last = model.last ?: return
    val now = rememberNow()
    HorizontalDivider(Modifier.padding(start = ICON_LINE), color = MaterialTheme.colorScheme.outlineVariant)
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = Space.m, vertical = Space.s),
        horizontalArrangement = Arrangement.spacedBy(Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.History,
            contentDescription = null,
            modifier = Modifier.size(INDICATOR_SIZE),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(Modifier.weight(1f)) {
            QuietText(ActivityText.LAST)
            Text(model.lastLabel.orEmpty(), style = MaterialTheme.typography.bodyMedium)
        }
        QuietText(last.finishedAgo(now))
    }
}

@Composable
private fun TaskRow(task: ActivityTask) {
    val clockTime = rememberClockTime()
    val isRunning = task.state == ActivityState.RUNNING || task.state == null
    val progress = task.progress
    CardRow(
        title = task.title,
        detail = task.statusText(clockTime),
        current = rememberCurrentText(task),
        indicator = {
            when (task.state) {
                ActivityState.WAITING -> StateIcon(ActivityIcon.WAITING)
                ActivityState.DONE -> StateIcon(ActivityIcon.DONE)
                ActivityState.RUNNING, null -> ProgressRing(progress)
            }
        },
        below = { if (isRunning) TaskProgress(task, Modifier.padding(top = Space.xxs)) },
    ) {
        if (isRunning && progress != null) Text("${(progress * 100).toInt()}%", style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
private fun CardRow(
    title: String,
    detail: String?,
    indicator: @Composable () -> Unit,
    current: String? = null,
    below: @Composable () -> Unit = {},
    end: @Composable () -> Unit = {},
) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = CARD_ROW_HEIGHT).padding(horizontal = Space.m, vertical = Space.s),
        horizontalArrangement = Arrangement.spacedBy(Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        indicator()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (current != null) QuietText(current, maxLines = 1)
            if (detail != null) QuietText(detail)
            below()
        }
        end()
    }
}

/** The row in a menu, while there is something to tell. It keeps its height with one and with two lines. */
@Composable
internal fun ActivityMenuRow(
    text: ActivityMenuText,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        modifier
            .fillMaxWidth()
            .keepsFocus()
            .focusShape(Corners.medium)
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clearAndSetSemantics { contentDescription = text.label }
                .heightIn(min = settingRowHeight)
                .padding(horizontal = Space.m, vertical = Space.xxs),
            horizontalArrangement = Arrangement.spacedBy(Space.m),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val icon = text.icon
            if (icon == null) ProgressRing(text.progress, hasProblems = text.problems != null) else StateIcon(icon)
            val detail = text.shownDetail
            Column(Modifier.weight(1f)) {
                Text(
                    text = text.title,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = if (detail == null) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (detail != null) {
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (detail == text.problems) WarningColor else secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = secondary)
        }
    }
}

@Composable
private fun StateIcon(icon: ActivityIcon) =
    Icon(icon.image, contentDescription = null, modifier = Modifier.size(INDICATOR_SIZE), tint = icon.color)

private val ActivityIcon.image: ImageVector
    get() = when (this) {
        ActivityIcon.WAITING -> Icons.Rounded.Pause
        ActivityIcon.DONE -> Icons.Rounded.CheckCircle
        ActivityIcon.ATTENTION -> Icons.Rounded.ErrorOutline
    }

private val ActivityIcon.color: Color
    get() = when (this) {
        ActivityIcon.WAITING, ActivityIcon.ATTENTION -> WarningColor
        ActivityIcon.DONE -> DoneColor
    }

/** It turns while it isn't known how much is done. */
@Composable
private fun ProgressRing(
    progress: Float?,
    hasProblems: Boolean = false,
) {
    val color = if (hasProblems) WarningColor else MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val modifier = Modifier.size(INDICATOR_SIZE).clearAndSetSemantics {}
    if (progress == null && !prefersReducedMotion()) {
        CircularProgressIndicator(modifier, color = color, trackColor = track, strokeWidth = 3.dp)
    } else {
        CircularProgressIndicator(
            progress = { progress ?: UNKNOWN_PROGRESS },
            modifier = modifier,
            color = color,
            trackColor = track,
            strokeWidth = 3.dp,
        )
    }
}
