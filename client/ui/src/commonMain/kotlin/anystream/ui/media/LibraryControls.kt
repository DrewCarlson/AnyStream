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
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import anystream.models.LibraryFilters
import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.models.MediaKind
import anystream.models.VideoResolution
import anystream.models.languageName
import anystream.presentation.library.LibraryScreenModel
import anystream.presentation.library.WatchedFilter
import anystream.presentation.library.addedWithinLabel
import anystream.presentation.library.audiobookLabel
import anystream.presentation.library.bookLabel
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
import anystream.ui.components.ChoiceChip
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.OverflowMenu
import anystream.ui.components.RemovableChip
import anystream.ui.components.RoundIconButton
import anystream.ui.components.SheetTitle
import anystream.ui.home.menuAction
import anystream.ui.playlist.PlaylistNameDialog
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.keepsFocus
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin
import anystream.ui.util.takesFocus

/** The buttons in the header of a library with movies or shows. */
@Composable
internal fun LibraryActions(
    model: LibraryScreenModel.Loaded,
    filters: LibraryFilters,
) {
    val query = model.query
    TitleOptionsButton(
        query = query,
        sorts = model.library.sorts(filters).map { it to it.label },
        filters = filters,
        hasWatched = true,
        resultLabel = model.library.countLabel(model.total).takeIf { model.loadedQuery == query },
        onQueryChange = model.onQueryChange,
    )
    val actions = MenuGroup(
        MenuAction("Play a random title", Icons.Rounded.Shuffle, onClick = model.onPlaySomething),
        model.homePin?.menuAction(),
    )
    OverflowMenu(listOf(actions), title = model.library.name, isFilled = false)
}

/**
 * What the titles are filtered by, there is no space for it without any filter.
 *
 * @param onSave keeps the filters as a collection, null when that isn't possible.
 */
@Composable
internal fun ActiveFilters(
    query: LibraryQuery,
    filters: LibraryFilters,
    onQueryChange: (LibraryQuery) -> Unit,
    hasWatched: Boolean = false,
    /** Books have other names for some filters. */
    mediaKind: MediaKind? = null,
    onSave: ((name: String) -> Unit)? = null,
) {
    if (query.filterCount == 0) return
    var isSaving by rememberSaveable { mutableStateOf(false) }
    ChipRow {
        FilterChips(query, filters, onQueryChange, hasWatched, mediaKind)
        if (onSave != null) LinkChip("Save as collection", Icons.Rounded.Add, onClick = { isSaving = true })
    }
    onSave?.takeIf { isSaving }?.let {
        PlaylistNameDialog("Save as collection", "Save", it, onDismiss = { isSaving = false })
    }
}

/** One line of chips below a title, which can be scrolled in small windows. */
@Composable
internal fun ChipRow(content: @Composable () -> Unit) {
    Row(
        modifier = Modifier
            .focusRestorer()
            .focusGroup()
            .horizontalScroll(rememberScrollState())
            .padding(start = screenMargin, end = screenEndMargin),
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
    ) { content() }
}

/** The links of a library, there is no space for them without any. */
@Composable
internal fun LinkChips(links: List<LibraryLink>) {
    if (links.isNotEmpty()) ChipRow { links.forEach { key(it.label) { LinkChip(it.label, it.icon, it.onClick) } } }
}

/** Opens another page, unlike a [ChoiceChip]. */
@Composable
internal fun LinkChip(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    AssistChip(
        onClick = onClick,
        modifier = Modifier.keepsFocus(),
        label = { Text(label, style = MaterialTheme.typography.bodyMedium, maxLines = 1) },
        leadingIcon = { Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp)) },
        shape = Corners.full,
        border = null,
        colors = AssistChipDefaults.assistChipColors(
            containerColor = scheme.surfaceContainerHighest,
            labelColor = scheme.onSurface,
            leadingIconContentColor = scheme.onSurface,
        ),
    )
}

/**
 * Opens a sheet with the order and all filters of titles.
 *
 * @param sorts what the list can be sorted by, with names.
 * @param hasWatched whether the titles can be watched.
 * @param mediaKind only for books, which have other names for some filters.
 * @param resultLabel what the filters leave, like "16 movies". Null until it is known.
 */
@Composable
internal fun TitleOptionsButton(
    query: LibraryQuery,
    sorts: List<Pair<LibrarySort, String>>,
    filters: LibraryFilters,
    resultLabel: String?,
    onQueryChange: (LibraryQuery) -> Unit,
    hasWatched: Boolean = false,
    mediaKind: MediaKind? = null,
) {
    val sort = query.sort
    val count = query.filterCount
    val sortLabel = sorts.firstOrNull { it.first == sort }?.second ?: sort.label
    OptionsButton(
        icon = Icons.Rounded.FilterList,
        label = "Sort and filter",
        state = listOfNotNull(
            sortLabel,
            sort.directionLabel(query.isDescending),
            if (count == 0) null else "$count active",
        ).joinToString(),
        badge = if (count == 0) null else "$count",
        doneLabel = if (count == 0 || resultLabel == null) "Done" else "Show $resultLabel",
        onClear = { onQueryChange(query.withoutFilters()) }.takeIf { count > 0 },
        groups = {
            val filterGroups = filterGroups(query, filters, hasWatched, mediaKind).map { group ->
                OptionGroup(group.title, group.options.map { Option(it.label, it.isSelected) { onQueryChange(it.toggled) } })
            }
            sortGroups(query, sorts, onQueryChange) + filterGroups
        },
    )
}

private fun sortGroups(
    query: LibraryQuery,
    sorts: List<Pair<LibrarySort, String>>,
    onQueryChange: (LibraryQuery) -> Unit,
): List<OptionGroup> {
    val sort = query.sort
    val isUsuallyDescending = LibraryQuery(sort).isDescending
    return listOf(
        OptionGroup(
            title = "Sort by",
            options = sorts.map { (value, label) ->
                Option(label, isSelected = value == sort) {
                    if (value != sort) onQueryChange(query.copy(sort = value, descending = null))
                }
            },
        ),
        OptionGroup(
            title = "Order",
            options = listOf(isUsuallyDescending, !isUsuallyDescending).map { isDescending ->
                Option(sort.directionLabel(isDescending), isSelected = isDescending == query.isDescending) {
                    onQueryChange(query.copy(descending = isDescending.takeIf { it != isUsuallyDescending }))
                }
            },
        ),
    )
}

/** For lists that only have names. */
@Composable
internal fun NameOrderButton(
    isDescending: Boolean,
    onChange: (isDescending: Boolean) -> Unit,
) {
    val sort = LibrarySort.TITLE
    SortButton(
        title = "Order",
        options = listOf(false, true).map { it to sort.directionLabel(it) },
        selected = isDescending,
        onSelect = onChange,
    )
}

/** For lists that can be sorted but not filtered. */
@Composable
internal fun <T> SortButton(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    val actions = options.map { (value, label) -> MenuAction(label, isSelected = value == selected) { onSelect(value) } }
    OverflowMenu(
        groups = listOf(MenuGroup(actions, title)),
        label = "Sort",
        isFilled = false,
        icon = Icons.AutoMirrored.Rounded.Sort,
        state = options.firstOrNull { it.first == selected }?.second,
    )
}

private class OptionGroup(
    val title: String,
    val options: List<Option>,
)

private class Option(
    val label: String,
    val isSelected: Boolean,
    val onClick: () -> Unit,
)

/** @param onClear null when there is nothing to clear. */
@Composable
private fun OptionsButton(
    icon: ImageVector,
    label: String,
    state: String,
    badge: String?,
    doneLabel: String,
    onClear: (() -> Unit)?,
    groups: () -> List<OptionGroup>,
) {
    var isOpen by rememberSaveable { mutableStateOf(false) }
    RoundIconButton(icon, label, onClick = { isOpen = true }, isFilled = false, state = state, badge = badge)
    if (isOpen) {
        BottomSheet(onDismiss = { isOpen = false }) {
            SheetTitle(label)
            OptionsSheet(groups(), doneLabel, onClear, onDone = { isOpen = false })
        }
    }
}

/** Every choice is applied at once, the button only leads back to the result. */
@Composable
private fun OptionsSheet(
    groups: List<OptionGroup>,
    doneLabel: String,
    onClear: (() -> Unit)?,
    onDone: () -> Unit,
) {
    val keyFocus = LocalKeyFocus.current
    val doneButton = remember { FocusRequester() }
    val startIndex = remember {
        groups
            .first()
            .options
            .indexOfFirst(Option::isSelected)
            .coerceAtLeast(0)
    }
    Column(
        modifier = Modifier.padding(horizontal = Space.l),
        verticalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        groups.forEachIndexed { groupIndex, group ->
            ChipGroup(group.title) {
                group.options.forEachIndexed { index, option ->
                    ChoiceChip(
                        label = option.label,
                        isSelected = option.isSelected,
                        onClick = option.onClick,
                        modifier = Modifier.takesFocus(groupIndex == 0 && index == startIndex),
                    )
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(
                enabled = onClear != null,
                onClick = {
                    // Disabled this button loses the focus.
                    if (keyFocus.isShown) doneButton.requestFocus()
                    onClear?.invoke()
                },
            ) {
                Text("Clear filters")
            }
            Spacer(Modifier.weight(1f))
            Button(onClick = onDone, modifier = Modifier.focusRequester(doneButton)) { Text(doneLabel) }
        }
    }
}

/** The filters of [query] for a [ChipRow], pressing one removes it. */
@Composable
private fun FilterChips(
    query: LibraryQuery,
    filters: LibraryFilters,
    onQueryChange: (LibraryQuery) -> Unit,
    hasWatched: Boolean,
    mediaKind: MediaKind?,
) {
    filterGroups(query, filters, hasWatched, mediaKind).flatMap { it.options }.filter { it.isSelected }.forEach { option ->
        key(option.chipLabel) { RemovableChip(option.chipLabel) { onQueryChange(option.toggled) } }
    }
    if (query.filterCount > 1) ChoiceChip("Clear all", isSelected = false, onClick = { onQueryChange(query.withoutFilters()) })
}

private class FilterGroup(
    val title: String,
    val options: List<FilterOption>,
)

private class FilterOption(
    val label: String,
    /** Is also clear without the title of the group. */
    val chipLabel: String,
    val isSelected: Boolean,
    /** What is listed after this option was pressed. */
    val toggled: LibraryQuery,
)

/** Only those with something to choose. */
private fun filterGroups(
    query: LibraryQuery,
    filters: LibraryFilters,
    hasWatched: Boolean,
    mediaKind: MediaKind?,
): List<FilterGroup> {
    /** What is [selected] can be gone from the library, it still has to be possible to remove it. */
    fun <T : Any> group(
        title: String,
        values: List<T>,
        selected: T?,
        label: (T) -> String,
        chipLabel: (T) -> String = label,
        change: (T?) -> LibraryQuery,
    ) = FilterGroup(
        title = title,
        options = (values + listOfNotNull(selected)).distinct().map { value ->
            val isSelected = value == selected
            FilterOption(label(value), chipLabel(value), isSelected, change(value.takeUnless { isSelected }))
        },
    )

    val isBook = mediaKind == MediaKind.BOOK || mediaKind == MediaKind.AUDIOBOOK
    val watchedLabel = when (mediaKind) {
        MediaKind.BOOK -> WatchedFilter::bookLabel
        MediaKind.AUDIOBOOK -> WatchedFilter::audiobookLabel
        else -> WatchedFilter::label
    }
    val genreNames = filters.genres.associate { it.id to it.name }
    val watchedValues = if (hasWatched) filters.watchedFilters(query.watchedFilter).mapNotNull { it.first } else emptyList()
    return listOf(
        group(if (isBook) "Progress" else "Watched", watchedValues, query.watchedFilter, watchedLabel) { query.withWatched(it) },
        group("Genre", filters.genres.map { it.id }, query.genre, { genreNames[it] ?: "Genre" }) { query.copy(genre = it) },
        group("Decade", filters.decades.sortedDescending(), query.decade, { "${it}s" }) { query.copy(decade = it) },
        group("Age rating", filters.contentRatings, query.contentRating, { it }) { query.copy(contentRating = it) },
        group("Score", filters.minRatings, query.minRating, { "$it% or better" }, { "Score of $it% or better" }) {
            query.copy(minRating = it)
        },
        group("Resolution", filters.resolutions, query.resolution, VideoResolution::label) { query.copy(resolution = it) },
        // Only those with HDR can be asked for.
        group("Picture", listOf(true).filter { filters.hasHdr }, query.isHdr, { "HDR" }) { query.copy(isHdr = it) },
        group(
            title = if (isBook) "Language" else "Audio language",
            values = filters.audioLanguages,
            selected = query.audioLanguage,
            label = ::languageName,
            chipLabel = { if (isBook) languageName(it) else "Audio: ${languageName(it)}" },
        ) { query.copy(audioLanguage = it) },
        group("Added", filters.addedWithin, query.addedWithin, ::addedWithinLabel, { "Added ${addedWithinLabel(it).lowercase()}" }) {
            query.copy(addedWithin = it)
        },
    ).filter { it.options.isNotEmpty() }
}

@Composable
internal fun <T> ChoiceGroup(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    ChipGroup(title) {
        options.forEach { (value, label) ->
            ChoiceChip(label, isSelected = value == selected, onClick = { onSelect(value) })
        }
    }
}

@Composable
private fun ChipGroup(
    title: String,
    content: @Composable () -> Unit,
) {
    Column {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.xs)) { content() }
    }
}
