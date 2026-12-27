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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import anystream.models.api.SettingOption
import anystream.presentation.prepared.PreparedVersionModel
import anystream.presentation.server.OptimizeOrder
import anystream.presentation.server.OptimizedModel
import anystream.routing.OverviewPage
import anystream.ui.components.ChoiceChip
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.OverflowMenu
import anystream.ui.components.PageActionButton
import anystream.ui.components.RoundIconButton
import anystream.ui.components.ScreenHeader
import anystream.ui.components.UpdatingBar
import anystream.ui.forms.FieldHelp
import anystream.ui.forms.FieldLabel
import anystream.ui.forms.FormFrame
import anystream.ui.forms.OptionList
import anystream.ui.forms.QuestionDialog
import anystream.ui.forms.fieldSpace
import anystream.ui.profile.LoadingList
import anystream.ui.settings.ChoiceRow
import anystream.ui.settings.InfoRow
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsMessage
import anystream.ui.theme.Space
import anystream.ui.util.WindowSize
import anystream.ui.util.arrowKeys
import anystream.ui.util.fadesAtEnds
import anystream.ui.util.keepsFocus
import anystream.ui.util.keepsFocusInside
import anystream.ui.util.listWidth
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.scrollsToEnds
import anystream.ui.util.takesFocus
import anystream.ui.util.windowSize

/** What is transcoded before somebody plays it. */
@Composable
internal fun OptimizedPage(
    model: OptimizedModel,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var isOrdering by rememberSaveable { mutableStateOf(false) }
    val versions = model.versions
    val isEmpty = versions?.isEmpty() == true && model.filter == null
    ServerPageBox(model.feedback, modifier) {
        Column(Modifier.fillMaxSize()) {
            ScreenHeader(
                title = OverviewPage.OPTIMIZED.title,
                onBackClick = onBackClick,
                modifier = Modifier.listWidth(),
                subtitle = model.space,
            ) {
                val canOrder = model.order != null && !isEmpty
                val isCompact = windowSize == WindowSize.COMPACT
                if (canOrder && !isCompact) PageActionButton(Icons.Rounded.HighQuality, OptimizeOrder.RUN, onClick = { isOrdering = true })
                OptimizedMenu(model, onOrder = { isOrdering = true }.takeIf { canOrder && isCompact })
            }
            UpdatingBar(model.isBusy, "Working")
            if (model.filters.any { it.state != null && it.count > 0 }) Filters(model)
            when {
                versions == null && model.hasFailed -> ErrorState(OptimizedModel.FAILED, model.onRetry)

                versions == null -> LoadingList()

                isEmpty -> EmptyState(
                    message = OptimizedModel.EMPTY_TEXT,
                    icon = Icons.Rounded.HighQuality,
                    actionLabel = OptimizeOrder.RUN,
                    onAction = { isOrdering = true }.takeIf { model.order != null },
                )

                versions.isEmpty() -> EmptyState(OptimizedModel.EMPTY, Icons.Rounded.HighQuality)

                else -> VersionList(model, versions)
            }
        }
    }
    val order = model.order
    if (isOrdering && order != null) OrderDialog(order, onDismiss = { isOrdering = false })
    model.question?.let { question ->
        QuestionDialog(
            title = question.title,
            text = question.text,
            confirm = question.confirm,
            onDismiss = question.onDismiss,
            onConfirm = question.onConfirm,
            // "Cancel" would sound like what the question is about.
            stay = if (question.confirm.startsWith("Cancel")) "Keep" else "Cancel",
            isDangerous = question.isDangerous,
        )
    }
}

@Composable
private fun OptimizedMenu(
    model: OptimizedModel,
    onOrder: (() -> Unit)?,
) {
    val settings = listOfNotNull(
        model.spaceLink?.let { link -> MenuAction(link.title, Icons.Rounded.Storage) { model.onSettingClicked(link) } },
        model.hoursLink?.let { link -> MenuAction(link.title, Icons.Rounded.Schedule) { model.onSettingClicked(link) } },
    )
    val delete = model.deleteAll?.takeIf { it.isEnabled }?.let { action ->
        MenuAction(action.title, Icons.Rounded.Delete, isDestructive = action.isDangerous, onClick = action.onRun)
    }
    val order = onOrder?.let { MenuAction(OptimizeOrder.TITLE, Icons.Rounded.HighQuality, onClick = it) }
    OverflowMenu(listOf(MenuGroup(order), MenuGroup(settings), MenuGroup(delete)), isFilled = false)
}

@Composable
private fun Filters(model: OptimizedModel) {
    FlowRow(
        modifier = Modifier.listWidth().padding(horizontal = Space.m),
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        model.filters.filter { it.state == null || it.count > 0 || it.state == model.filter }.forEach { filter ->
            key(filter.state) {
                ChoiceChip(
                    label = "${filter.label} (${filter.count})",
                    isSelected = filter.state == model.filter,
                    onClick = { model.onFilterChanged(filter.state) },
                    modifier = Modifier.keepsFocus(isFirst = filter.state == null),
                )
            }
        }
    }
}

@Composable
private fun VersionList(
    model: OptimizedModel,
    versions: List<PreparedVersionModel>,
) {
    val state = rememberLazyListState()
    LazyColumn(
        state = state,
        modifier = Modifier
            .keepsFocusInside()
            .fillMaxSize()
            .fadesAtEnds(state)
            .scrollsToEnds(state),
        contentPadding = PaddingValues(top = Space.xs, bottom = Space.xs + navigationBarHeight()),
    ) {
        model.waitingFor?.let { reason -> item(key = "waiting") { SettingsMessage(reason, Modifier.listWidth()) } }
        items(versions, key = { it.id }, contentType = { "version" }) { version ->
            InfoRow(
                title = version.name,
                details = listOf("${version.quality} · ${version.state}"),
                problem = version.problem,
                modifier = Modifier.listWidth(),
            ) {
                Row {
                    if (version.canRetry) VersionButton("Try again", Icons.Rounded.Refresh, version) { model.onTryAgain(version) }
                    if (version.isQueued) {
                        VersionButton("Cancel", Icons.Rounded.Close, version) { model.onDelete(version) }
                    } else {
                        VersionButton("Delete", Icons.Rounded.Delete, version) { model.onDelete(version) }
                    }
                }
            }
        }
        if (model.hasFailed) {
            item(key = "failed") { RetryMessage(OptimizedModel.FAILED, model.onRetry, Modifier.listWidth()) }
        } else if (model.hasMore) {
            item(key = "more") {
                LaunchedEffect(versions.size, model.isLoading) { if (!model.isLoading) model.onShowMore() }
                SettingsMessage("Loading…", Modifier.listWidth())
            }
        }
    }
}

@Composable
private fun VersionButton(
    text: String,
    icon: ImageVector,
    version: PreparedVersionModel,
    onClick: () -> Unit,
) {
    RoundIconButton(icon, "$text: ${version.name}, ${version.quality}", onClick, isFilled = false)
}

@Composable
private fun OrderDialog(
    order: OptimizeOrder,
    onDismiss: () -> Unit,
) {
    FormFrame(
        title = OptimizeOrder.TITLE,
        mainText = OptimizeOrder.RUN,
        onMain = {
            onDismiss()
            order.onOrder()
        },
        onClose = onDismiss,
        hasChanges = false,
        isBusy = false,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(fieldSpace)) {
            Text(OptimizeOrder.HELP, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Column {
                FieldLabel("Library")
                OptionList(
                    options = order.libraries.map { SettingOption(it.id.value, it.name) },
                    selected = order.libraryId.value,
                    onChoose = { id -> order.onLibraryChanged(order.libraries.first { it.id.value == id }.id) },
                )
            }
            Column {
                FieldLabel("Quality")
                OptionList(
                    options = order.qualities.map { SettingOption(it.label, it.label) },
                    selected = order.quality.label,
                    onChoose = { label -> order.onQualityChanged(order.qualities.first { it.label == label }) },
                )
                FieldHelp(OptimizeOrder.QUALITY_HELP)
            }
        }
    }
}
