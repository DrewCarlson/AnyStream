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
package anystream.ui.server

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import anystream.client.util.attentionText
import anystream.client.util.statusText
import anystream.client.util.title
import anystream.models.api.ActivityKind
import anystream.models.api.ActivitySnapshot
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import anystream.models.api.ActivityWaitingReason
import anystream.presentation.server.ActivityModel
import anystream.presentation.server.AttentionAction
import anystream.presentation.server.AttentionGroup
import anystream.presentation.server.RecentActivity
import anystream.presentation.server.pauseEndText
import anystream.routing.OverviewPage
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.OverflowMenu
import anystream.ui.forms.RenameSheet
import anystream.ui.forms.RowButton
import anystream.ui.manage.TitleFinderSheet
import anystream.ui.settings.ActionRow
import anystream.ui.settings.ICON_LINE
import anystream.ui.settings.InfoRow
import anystream.ui.settings.LoadingRows
import anystream.ui.settings.ROW_HEIGHT
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsGroup
import anystream.ui.settings.SettingsMessage
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.prefersReducedMotion
import anystream.ui.util.rememberClockTime
import kotlin.time.Clock
import kotlin.time.Instant

/** A TV can't, choosing a title takes too much typing. */
internal const val FIX_ELSEWHERE = "Open AnyStream in a browser or on your phone to fix them"

/** Files that need attention don't hide what else is on the page. */
private const val SHORT_LIST = 4

/** What the server works on, what has to be decided and what it has done. */
@Composable
internal fun ActivityPage(
    model: ActivityModel,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var openedTask by rememberSaveable { mutableStateOf(model.firstTaskId) }
    LaunchedEffect(openedTask) { model.onTaskShown(openedTask) }
    model.rename?.let { RenameSheet(it) }
    var reviewedGroup by rememberSaveable { mutableStateOf<String?>(null) }
    var isPausing by rememberSaveable { mutableStateOf(false) }
    val snapshot = model.snapshot
    val isPaused = snapshot?.isPaused == true
    ServerSettings(
        title = OverviewPage.ACTIVITY.title,
        feedback = model.feedback,
        onBackClick = onBackClick,
        modifier = modifier,
        actions = {
            if (snapshot != null && model.canPause) {
                OverflowMenu(
                    groups = listOf(MenuGroup(pauseAction(isPaused, onPause = { isPausing = true }, onResume = model.onResume))),
                    isFilled = false,
                )
            }
        },
    ) {
        when {
            snapshot != null -> {
                ActivityRows(model, snapshot, onTaskClick = { openedTask = it.id }, onReviewClick = { reviewedGroup = it.id })
                model.schedules?.let { ScheduleRows(it, model.onSettingClicked) }
            }

            model.isServerOutdated -> {
                SettingsMessage("Update your server to see what it's working on.", Modifier.padding(vertical = Space.xs))
            }

            model.hasFailed -> {
                RetryMessage("Couldn't load the activity.", model.onRetry, isFirst = true)
            }

            else -> {
                SettingsGroup(title = null) { LoadingRows(count = 3) }
            }
        }
    }
    val shownTask = snapshot?.tasks?.firstOrNull { it.id == openedTask }
    val shownGroup = model.attention?.firstOrNull { it.id == reviewedGroup }
    // They can come back with the same ID, which shouldn't open the sheet again.
    LaunchedEffect(openedTask, snapshot == null, shownTask == null) {
        if (snapshot != null && shownTask == null) openedTask = null
    }
    LaunchedEffect(reviewedGroup, model.attention == null, shownGroup == null) {
        if (model.attention != null && shownGroup == null) reviewedGroup = null
    }
    shownTask?.let { task ->
        TaskSheet(
            task = task,
            status = task.shownStatus(),
            items = model.taskItems,
            pauseAction = pauseAction(isPaused, onPause = { isPausing = true }, onResume = model.onResume).takeIf { model.canPause },
            onCancel = { model.onCancel(task) },
            onTryNow = { model.onTryNow(task) },
            onDismiss = { openedTask = null },
        )
    }
    shownGroup?.let { ReviewSheet(it, onDismiss = { reviewedGroup = null }) }
    if (isPausing) PauseSheet(model.onPause, onDismiss = { isPausing = false })
    model.titleFinder?.let { TitleFinderSheet(it) }
    EpisodeSheets(model.episodeFiles, model.episodePicker)
    model.failures?.let { FailuresSheet(it) }
    model.entryItems?.let { EntrySheet(it) }
}

private fun pauseAction(
    isPaused: Boolean,
    onPause: () -> Unit,
    onResume: () -> Unit,
): MenuAction =
    if (isPaused) {
        MenuAction("Resume background work", Icons.Rounded.PlayArrow, onClick = onResume)
    } else {
        MenuAction("Pause background work", Icons.Rounded.Pause, onClick = onPause)
    }

@Composable
private fun ActivityRows(
    model: ActivityModel,
    snapshot: ActivitySnapshot,
    onTaskClick: (ActivityTask) -> Unit,
    onReviewClick: (AttentionGroup) -> Unit,
) {
    val (waiting, running) = snapshot.tasks.partition { it.state == ActivityState.WAITING }
    val hasAttention = snapshot.attentionCount > 0
    if (snapshot.isPaused) PausedRow(snapshot.pausedUntil, onResume = model.onResume.takeIf { model.canPause })
    if (snapshot.tasks.isEmpty() && !hasAttention && !snapshot.isPaused) {
        SettingsGroup(title = null) {
            InfoRow(
                title = "Everything is up to date",
                details = emptyList(),
                isFirst = true,
                leading = { Icon(Icons.Rounded.CheckCircle, contentDescription = null, Modifier.size(22.dp), tint = DoneColor) },
            )
        }
    }
    TaskGroup("Running", running, onTaskClick, isFirst = true)
    TaskGroup("Waiting", waiting, onTaskClick, isFirst = running.isEmpty())
    if (hasAttention) {
        SettingsGroup("Needs attention") {
            if (LocalKeyFocus.current.isTelevision) {
                InfoRow(
                    title = attentionText(snapshot.attentionCount),
                    details = listOf(FIX_ELSEWHERE),
                    isFirst = snapshot.tasks.isEmpty(),
                )
            } else {
                AttentionRows(
                    groups = model.attention,
                    hasMore = model.hasMoreAttention,
                    hasFailed = model.hasAttentionFailed,
                    onShowMore = model.onShowMoreAttention,
                    onRetry = model.onRetryAttention,
                    onReviewClick = onReviewClick,
                    isFirst = snapshot.tasks.isEmpty(),
                    isShort = true,
                )
            }
        }
    }
    if (model.recent.isNotEmpty() || model.hasRecentFailed) {
        RecentGroup(model, isFirst = snapshot.tasks.isEmpty() && !hasAttention)
    }
}

@Composable
private fun PausedRow(
    until: Instant?,
    onResume: (() -> Unit)?,
) {
    val clockTime = rememberClockTime()
    val end = until?.let { pauseEndText(it, Clock.System.now(), formatTime = clockTime) } ?: "it's resumed"
    SettingsGroup(title = null) {
        InfoRow(
            title = "Background work is paused",
            details = listOf("Until $end"),
        ) {
            if (onResume != null) RowButton("Resume", onResume)
        }
    }
}

@Composable
private fun TaskGroup(
    title: String,
    tasks: List<ActivityTask>,
    onClick: (ActivityTask) -> Unit,
    isFirst: Boolean,
) {
    if (tasks.isEmpty()) return
    SettingsGroup(title, lineStart = ICON_LINE) {
        tasks.forEachIndexed { index, task ->
            key(task.id) { TaskRow(task, onClick = { onClick(task) }, isFirst = isFirst && index == 0) }
        }
    }
}

/** A pause can end on another day. */
@Composable
private fun ActivityTask.shownStatus(): String? {
    val clockTime = rememberClockTime()
    return statusText { time ->
        if (waiting == ActivityWaitingReason.PAUSED) pauseEndText(time, Clock.System.now(), formatTime = clockTime) else clockTime(time)
    }
}

@Composable
private fun TaskRow(
    task: ActivityTask,
    onClick: () -> Unit,
    isFirst: Boolean,
) {
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = Modifier
            .keepsFocus(isFirst)
            .focusShape(Corners.medium)
            .clickable(onClickLabel = "Show details", role = Role.Button, onClick = onClick)
            .fillMaxWidth()
            .heightIn(min = ROW_HEIGHT)
            .padding(horizontal = Space.m, vertical = Space.s),
        horizontalArrangement = Arrangement.spacedBy(Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(task.kind.icon, contentDescription = null, tint = secondary, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(task.title, style = MaterialTheme.typography.bodyLarge)
            task.shownStatus()?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = secondary) }
            TaskProgress(task, Modifier.padding(top = Space.xxs))
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = secondary)
    }
}

/** The text next to it tells the same. */
@Composable
internal fun TaskProgress(
    task: ActivityTask,
    modifier: Modifier = Modifier,
) {
    val isWaiting = task.state == ActivityState.WAITING
    val scheme = MaterialTheme.colorScheme
    val color = if (isWaiting) scheme.onSurfaceVariant else scheme.primary
    val barModifier = modifier.fillMaxWidth().clearAndSetSemantics {}
    val progress = if (task.state == ActivityState.DONE) 1f else task.progress
    if (progress == null && isWaiting) return
    if (progress == null && !prefersReducedMotion()) {
        LinearProgressIndicator(barModifier, color = color, trackColor = scheme.surfaceContainerHighest)
    } else {
        LinearProgressIndicator(
            progress = { progress ?: 0f },
            modifier = barModifier,
            color = color,
            trackColor = scheme.surfaceContainerHighest,
            drawStopIndicator = {},
        )
    }
}

private val ActivityKind?.icon: ImageVector
    get() = when (this) {
        ActivityKind.SCAN -> Icons.Rounded.Search
        ActivityKind.DOWNLOAD -> Icons.Rounded.Download
        ActivityKind.IMPORT -> Icons.Rounded.VideoLibrary
        ActivityKind.METADATA -> Icons.Rounded.Refresh
        ActivityKind.PREVIEWS -> Icons.Rounded.PhotoLibrary
        ActivityKind.MARKERS -> Icons.Rounded.FastForward
        ActivityKind.LOUDNESS -> Icons.Rounded.GraphicEq
        ActivityKind.OPTIMIZE -> Icons.Rounded.HighQuality
        ActivityKind.SERVER_TASK, null -> Icons.Rounded.Schedule
    }

@Composable
internal fun AttentionRows(
    groups: List<AttentionGroup>?,
    hasMore: Boolean,
    hasFailed: Boolean,
    onShowMore: () -> Unit,
    onRetry: () -> Unit,
    onReviewClick: (AttentionGroup) -> Unit,
    isFirst: Boolean,
    isShort: Boolean = false,
) {
    if (groups == null && !hasFailed) LoadingRows(count = 1)
    val all = groups.orEmpty()
    var isAllShown by rememberSaveable { mutableStateOf(!isShort) }
    val shown = if (isAllShown || all.size <= SHORT_LIST + 1) all else all.take(SHORT_LIST)
    shown.forEachIndexed { index, group ->
        // The explanation is long and the same for many files.
        val previous = shown.getOrNull(index - 1)?.details.orEmpty()
        val details = group.details.filterIndexed { line, text -> line == 0 || text != previous.getOrNull(line) }
        key(group.id) { AttentionRow(group, details, onReviewClick = { onReviewClick(group) }, isFirst = isFirst && index == 0) }
    }
    if (shown.size < all.size) {
        ActionRow("Show all", { isAllShown = true })
    } else if (hasFailed) {
        RetryMessage("Couldn't load these files.", onRetry, isFirst = isFirst && groups == null)
    } else if (hasMore) {
        ActionRow("Show more", onShowMore)
    }
}

@Composable
private fun AttentionRow(
    group: AttentionGroup,
    details: List<String>,
    onReviewClick: () -> Unit,
    isFirst: Boolean,
) {
    InfoRow(title = group.name, details = details, isFirst = isFirst) {
        val action = group.action ?: return@InfoRow
        RowButton(
            text = group.actionLabel,
            onClick = {
                when (action) {
                    AttentionAction.CHOOSE_TITLE -> group.onChooseTitle()
                    AttentionAction.REVIEW_MATCH -> onReviewClick()
                    AttentionAction.TRY_AGAIN -> group.onTryAgain()
                }
            },
            label = "${group.actionLabel}: ${group.name}",
        )
    }
    group.onImprove?.let { ActionRow("Improve match", it) }
}

@Composable
private fun RecentGroup(
    model: ActivityModel,
    isFirst: Boolean,
) {
    SettingsGroup("Recent") {
        model.recent.forEachIndexed { index, activity -> key(activity.id) { RecentRow(activity, isFirst = isFirst && index == 0) } }
        if (model.hasRecentFailed) {
            RetryMessage("Couldn't load recent activity.", model.onShowMoreRecent, isFirst = isFirst && model.recent.isEmpty())
        } else if (model.hasMoreRecent) {
            ActionRow("Show more", model.onShowMoreRecent)
        }
    }
}

@Composable
private fun RecentRow(
    activity: RecentActivity,
    isFirst: Boolean,
) {
    InfoRow(
        title = activity.title,
        details = listOf(activity.details).filterNot { activity.hasProblem },
        problem = activity.details.takeIf { activity.hasProblem },
        isFirst = isFirst,
    ) {
        // There is only room for one, and its sheet leads to the files that failed.
        val showItems = activity.onShowItems
        val showFailures = activity.onShowFailures
        when {
            showItems != null -> RowButton("Details", showItems, label = "Details: ${activity.title}")
            showFailures != null -> RowButton("Show files", showFailures, label = "Show files: ${activity.title}")
        }
    }
}
