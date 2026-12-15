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
package anystream.ui.media

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.LibraryFilters
import anystream.models.LibraryQuery
import anystream.presentation.library.LibraryScreenModel
import anystream.presentation.library.WatchedFilter
import anystream.presentation.library.addedWithinLabel
import anystream.presentation.library.countLabel
import anystream.presentation.library.directionLabel
import anystream.presentation.library.filterCount
import anystream.presentation.library.isDescending
import anystream.presentation.library.label
import anystream.presentation.library.sorts
import anystream.presentation.library.watchedFilter
import anystream.presentation.library.watchedFilters
import anystream.presentation.library.withWatched
import anystream.presentation.library.withoutFilters
import anystream.ui.components.BottomSheet
import anystream.ui.playlist.PlaylistNameDialog
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.takesFocus

/** Shows how the library is sorted and filtered, and opens a sheet to change it. */
@Composable
internal fun LibraryControls(
    model: LibraryScreenModel.Loaded,
    filters: LibraryFilters,
    onCollectionsClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val query = model.query
    val onQueryChange = model.onQueryChange
    var isSheetOpen by rememberSaveable { mutableStateOf(false) }
    var isSaving by rememberSaveable { mutableStateOf(false) }
    Row(
        modifier = modifier
            .focusRestorer()
            .focusGroup()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ChoiceChip(
            label = "${query.sort.label}: ${query.sort.directionLabel(query.isDescending)}",
            isSelected = false,
            icon = Icons.AutoMirrored.Filled.Sort,
            description = "Sorted by ${query.sort.label}, ${query.sort.directionLabel(query.isDescending)}",
            onClick = { isSheetOpen = true },
        )
        ChoiceChip(
            label = "Filter",
            isSelected = false,
            icon = Icons.Default.FilterList,
            onClick = { isSheetOpen = true },
        )
        if (filters.hasCollections) {
            ChoiceChip(
                label = "Collections",
                isSelected = false,
                icon = Icons.Default.VideoLibrary,
                onClick = onCollectionsClick,
            )
        }
        ChoiceChip(
            label = "Unwatched",
            isSelected = query.watched == false,
            onClick = {
                onQueryChange(query.withWatched(WatchedFilter.UNWATCHED.takeIf { query.watchedFilter != it }))
            },
        )
        ChoiceChip(
            label = "Play something",
            isSelected = false,
            icon = Icons.Default.Shuffle,
            onClick = model.onPlaySomething,
        )
        query.watchedFilter?.takeIf { it != WatchedFilter.UNWATCHED }?.let { filter ->
            RemovableChip(filter.label) { onQueryChange(query.withWatched(null)) }
        }
        query.genre?.let { id ->
            RemovableChip(filters.genres.firstOrNull { it.id == id }?.name ?: "Genre") { onQueryChange(query.copy(genre = null)) }
        }
        query.decade?.let { decade ->
            RemovableChip("${decade}s") { onQueryChange(query.copy(decade = null)) }
        }
        query.contentRating?.let { rating ->
            RemovableChip(rating) { onQueryChange(query.copy(contentRating = null)) }
        }
        query.minRating?.let { rating ->
            RemovableChip("$rating% or better") { onQueryChange(query.copy(minRating = null)) }
        }
        query.resolution?.let { resolution ->
            RemovableChip(resolution.label) { onQueryChange(query.copy(resolution = null)) }
        }
        FileFilterChips(query, onQueryChange)
        query.addedWithin?.let { days ->
            RemovableChip("Added: ${addedWithinLabel(days)}") { onQueryChange(query.copy(addedWithin = null)) }
        }
        if (model.onSaveAsCollection != null) {
            ChoiceChip(
                label = "Save as collection",
                isSelected = false,
                icon = Icons.Default.Add,
                onClick = { isSaving = true },
            )
        }
    }
    model.onSaveAsCollection?.takeIf { isSaving }?.let { onSave ->
        PlaylistNameDialog("Save as collection", "Save", onSave, onDismiss = { isSaving = false })
    }
    if (isSheetOpen) {
        BottomSheet(onDismiss = { isSheetOpen = false }) {
            LibrarySheet(model, filters, onDone = { isSheetOpen = false })
        }
    }
}

/** Every choice is applied at once, the button only leads back to the result. */
@Composable
private fun LibrarySheet(
    model: LibraryScreenModel.Loaded,
    filters: LibraryFilters,
    onDone: () -> Unit,
) {
    val query = model.query
    val isUsuallyDescending = LibraryQuery(query.sort).isDescending
    val onQueryChange = model.onQueryChange
    val keyFocus = LocalKeyFocus.current
    val doneButton = remember { FocusRequester() }
    Column(
        modifier = Modifier.padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        ChoiceGroup(
            title = "Sort by",
            options = model.library.sorts(filters).map { it to it.label },
            selected = query.sort,
            takesFocus = true,
            onSelect = { onQueryChange(query.copy(sort = it, descending = null)) },
        )
        ChoiceGroup(
            title = "Order",
            options = listOf(isUsuallyDescending, !isUsuallyDescending).map { it to query.sort.directionLabel(it) },
            selected = query.isDescending,
            onSelect = { onQueryChange(query.copy(descending = it)) },
        )
        ChoiceGroup(
            title = "Show",
            options = filters.watchedFilters(query.watchedFilter),
            selected = query.watchedFilter,
            onSelect = { onQueryChange(query.withWatched(it)) },
        )
        OptionalChoiceGroup(
            title = "Genre",
            options = filters.genres.map { it.id to it.name },
            selected = query.genre,
            onSelect = { onQueryChange(query.copy(genre = it)) },
        )
        OptionalChoiceGroup(
            title = "Decade",
            options = filters.decades.sortedDescending().map { it to "${it}s" },
            selected = query.decade,
            onSelect = { onQueryChange(query.copy(decade = it)) },
        )
        OptionalChoiceGroup(
            title = "Age rating",
            options = filters.contentRatings.map { it to it },
            selected = query.contentRating,
            onSelect = { onQueryChange(query.copy(contentRating = it)) },
        )
        OptionalChoiceGroup(
            title = "Rating",
            options = filters.minRatings.map { it to "$it% or better" },
            selected = query.minRating,
            onSelect = { onQueryChange(query.copy(minRating = it)) },
        )
        OptionalChoiceGroup(
            title = "Resolution",
            options = filters.resolutions.map { it to it.label },
            selected = query.resolution,
            onSelect = { onQueryChange(query.copy(resolution = it)) },
        )
        FileFilterChoices(query, filters, onQueryChange)
        OptionalChoiceGroup(
            title = "Added",
            options = filters.addedWithin.map { it to addedWithinLabel(it) },
            selected = query.addedWithin,
            onSelect = { onQueryChange(query.copy(addedWithin = it)) },
        )
        Row {
            TextButton(
                enabled = query.filterCount > 0,
                onClick = {
                    // Disabled this button loses the focus.
                    if (keyFocus.isShown) doneButton.requestFocus()
                    onQueryChange(query.withoutFilters())
                },
            ) {
                Text("Clear filters")
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onDone, modifier = Modifier.focusRequester(doneButton)) {
                Text(
                    if (model.loadedQuery == query) "Show ${model.library.countLabel(model.total)}" else "Show",
                )
            }
        }
    }
}

@Composable
internal fun <T> OptionalChoiceGroup(
    title: String,
    options: List<Pair<T, String>>,
    selected: T?,
    onSelect: (T?) -> Unit,
) {
    if (options.isNotEmpty()) {
        ChoiceGroup(
            title = title,
            options = options,
            selected = selected,
            onSelect = { onSelect(it.takeIf { it != selected }) },
        )
    }
}

@Composable
internal fun <T> ChoiceGroup(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    takesFocus: Boolean = false,
) {
    Column {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { heading() },
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { (value, label) ->
                ChoiceChip(
                    label = label,
                    isSelected = value == selected,
                    onClick = { onSelect(value) },
                    modifier = Modifier.takesFocus(takesFocus && value == selected),
                )
            }
        }
    }
}

@Composable
internal fun RemovableChip(
    label: String,
    onRemove: () -> Unit,
) {
    ChoiceChip(
        label = label,
        isSelected = true,
        trailingIcon = Icons.Default.Close,
        description = "Remove filter $label",
        onClick = onRemove,
    )
}

@Composable
internal fun ChoiceChip(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
    description: String? = null,
) {
    FilterChip(
        selected = isSelected,
        onClick = onClick,
        modifier = modifier,
        label = {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = if (description == null) Modifier else Modifier.semantics { contentDescription = description },
            )
        },
        leadingIcon = icon?.let { { ChipIcon(it) } },
        trailingIcon = trailingIcon?.let { { ChipIcon(it) } },
        colors = FilterChipDefaults.filterChipColors(
            labelColor = Color.White,
            iconColor = Color.White,
            selectedContainerColor = MaterialTheme.colorScheme.primary,
            selectedLabelColor = Color.White,
            selectedLeadingIconColor = Color.White,
            selectedTrailingIconColor = Color.White,
        ),
    )
}

@Composable
private fun ChipIcon(icon: ImageVector) {
    Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
}
