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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import anystream.models.LibraryId
import anystream.models.MetadataId
import anystream.presentation.server.StorageItem
import anystream.presentation.server.StorageListModel
import anystream.presentation.server.StorageModel
import anystream.presentation.server.StorageVersionRow
import anystream.presentation.server.StorageView
import anystream.routing.OverviewPage
import anystream.ui.components.ChoiceChip
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.OverflowMenu
import anystream.ui.components.RoundIconButton
import anystream.ui.components.ScreenHeader
import anystream.ui.components.UpdatingBar
import anystream.ui.settings.ChoiceRow
import anystream.ui.settings.LoadingRows
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsGroup
import anystream.ui.settings.SettingsHeading
import anystream.ui.settings.SettingsMessage
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.BackHandler
import anystream.ui.util.fadesAtEnds
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.keepsFocusInside
import anystream.ui.util.listWidth
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.scrollsToEnds

private val UNWATCHED_DAYS = listOf(90 to "3 months", 180 to "6 months", 365 to "1 year", 730 to "2 years")
private const val REMOVE = "Remove from library"

/** What takes space, and how to get some back. */
@Composable
internal fun StorageList(
    model: StorageModel,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    onBackClick: () -> Unit,
) {
    val list = model.list
    val selectedCount = list.selectedCount
    BackHandler(enabled = selectedCount > 0, onBack = list.onClearSelection)
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(
            title = OverviewPage.STORAGE.title,
            onBackClick = onBackClick,
            modifier = Modifier.listWidth(),
            subtitle = if (selectedCount > 0) "$selectedCount selected" else null,
        ) {
            if (selectedCount > 0) {
                RoundIconButton(Icons.Rounded.Close, "Clear selection", list.onClearSelection, isFilled = false)
                RoundIconButton(Icons.Rounded.SelectAll, "Select all shown", list.onSelectAll, isFilled = false)
                RoundIconButton(Icons.Rounded.Delete, REMOVE, list.onRemoveSelected, isFilled = false, isEnabled = !model.isBusy)
            }
        }
        UpdatingBar(model.isBusy, "Working")
        val state = rememberLazyListState()
        LazyColumn(
            state = state,
            modifier = Modifier
                .keepsFocusInside()
                .fillMaxSize()
                .fadesAtEnds(state)
                .scrollsToEnds(state),
            contentPadding = PaddingValues(bottom = Space.l + navigationBarHeight()),
        ) {
            item(key = "summary") { StorageSummaryRows(model, Modifier.listWidth()) }
            item(key = "filters") { StorageFilters(list, Modifier.listWidth()) }
            titles(list, onMediaClick)
        }
    }
    model.removal?.let { StorageRemovalDialog(it) }
}

@Composable
private fun StorageFilters(
    list: StorageListModel,
    modifier: Modifier = Modifier,
) {
    val filter = list.filter
    Column(modifier) {
        SettingsHeading("Movies and shows", Modifier.padding(top = Space.m))
        FlowRow(
            modifier = Modifier.padding(horizontal = Space.m),
            horizontalArrangement = Arrangement.spacedBy(Space.xs),
        ) {
            StorageView.entries.forEach { view ->
                key(view) {
                    ChoiceChip(view.label, view == filter.view, { list.onFilterChanged(filter.copy(view = view)) }, Modifier.keepsFocus())
                }
            }
        }
        SettingsGroup(title = null) {
            ChoiceRow(
                label = "Library",
                description = null,
                options = listOf<Pair<LibraryId?, String>>(null to "All") + list.libraries.map { it.id to it.name },
                selected = filter.libraryId,
                isEnabled = true,
                onSelect = { list.onFilterChanged(filter.copy(libraryId = it)) },
            )
            if (filter.view == StorageView.UNWATCHED) {
                ChoiceRow(
                    label = "Not watched for",
                    description = "By any user, with nothing added since",
                    options = UNWATCHED_DAYS,
                    selected = filter.unwatchedDays,
                    isEnabled = true,
                    onSelect = { list.onFilterChanged(filter.copy(unwatchedDays = it)) },
                )
            }
        }
    }
}

private fun LazyListScope.titles(
    list: StorageListModel,
    onMediaClick: (metadataId: MetadataId) -> Unit,
) {
    val items = list.items
    items(items.orEmpty(), key = { it.id.value }, contentType = { it::class }) { item ->
        when (item) {
            is StorageItem.Title -> TitleRow(item, list, onMediaClick, Modifier.listWidth())
            is StorageItem.Versions -> VersionsRows(item, list, onMediaClick, Modifier.listWidth())
        }
    }
    when {
        list.hasFailed -> {
            item(key = "failed") { RetryMessage("Couldn't load the titles.", list.onRetry, Modifier.listWidth()) }
        }

        items == null -> {
            item(key = "loading") { Box(Modifier.listWidth()) { LoadingRows(count = 4) } }
        }

        list.hasMore -> {
            item(key = "more") {
                LaunchedEffect(items.size, list.isLoading) { if (!list.isLoading) list.onLoadMore() }
                SettingsMessage("Loading…", Modifier.listWidth())
            }
        }

        items.isEmpty() -> {
            item(key = "empty") {
                val message = if (list.filter.view == StorageView.VERSIONS) "No titles have multiple versions" else "No titles found"
                SettingsMessage(message, Modifier.listWidth())
            }
        }
    }
}

@Composable
private fun TitleRow(
    title: StorageItem.Title,
    list: StorageListModel,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isSelected = title.id in list.selectedTitles
    SelectableRow(
        label = title.title,
        details = title.details,
        value = title.size,
        isSelected = isSelected,
        onToggle = { list.onToggleTitle(title.id) },
        modifier = modifier,
    ) {
        OverflowMenu(
            groups = listOf(
                MenuGroup(MenuAction("Open details", Icons.Rounded.Info) { onMediaClick(title.id) }),
                MenuGroup(removeAction(isSelected, list.selectedCount) { list.onRemoveTitle(title.id) }),
            ),
            label = "More options for ${title.title}",
            title = title.title,
            isFilled = false,
        )
    }
}

@Composable
private fun VersionsRows(
    title: StorageItem.Versions,
    list: StorageListModel,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.padding(top = Space.xs)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Space.xs)
                .keepsFocus()
                .focusShape(Corners.small)
                .clickable(onClickLabel = "Open details", role = Role.Button) { onMediaClick(title.id) }
                .heightIn(min = 48.dp)
                .padding(horizontal = Space.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) { Text(title.title, style = MaterialTheme.typography.titleMedium) }
        title.files.forEach { version -> key(version.file.id.value) { VersionRow(version, list) } }
    }
}

@Composable
private fun VersionRow(
    version: StorageVersionRow,
    list: StorageListModel,
) {
    val id = version.file.id
    val isSelected = id in list.selectedFiles
    SelectableRow(
        label = version.label,
        details = version.file.path,
        value = if (version.isDuplicate) "Duplicate" else null,
        isSelected = isSelected,
        onToggle = { list.onToggleFile(id) },
    ) {
        OverflowMenu(
            groups = listOf(MenuGroup(removeAction(isSelected, list.selectedCount) { list.onRemoveFile(id) })),
            label = "More options for ${version.file.path}",
            title = version.label,
            isFilled = false,
        )
    }
}

/** The buttons for the selection are far away for a remote control. */
private fun removeAction(
    isSelected: Boolean,
    selectedCount: Int,
    onRemove: () -> Unit,
) = MenuAction(
    label = if (isSelected && selectedCount > 1) "Remove $selectedCount selected" else REMOVE,
    icon = Icons.Rounded.Delete,
    isDestructive = true,
    onClick = onRemove,
)

@Composable
private fun SelectableRow(
    label: String,
    details: String,
    value: String?,
    isSelected: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    menu: @Composable () -> Unit,
) {
    Row(
        modifier = modifier.padding(horizontal = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .keepsFocus()
                .focusShape(Corners.small)
                .toggleable(value = isSelected, role = Role.Checkbox, onValueChange = { onToggle() })
                .heightIn(min = 56.dp)
                .padding(Space.xs),
            horizontalArrangement = Arrangement.spacedBy(Space.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val secondary = MaterialTheme.colorScheme.onSurfaceVariant
            Checkbox(checked = isSelected, onCheckedChange = null)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, style = MaterialTheme.typography.bodyLarge)
                Text(details, style = MaterialTheme.typography.bodySmall, color = secondary)
            }
            if (value != null) Text(value, style = MaterialTheme.typography.bodyMedium, color = secondary)
        }
        menu()
    }
}
