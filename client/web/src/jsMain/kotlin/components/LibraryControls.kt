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
package anystream.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.activity.BiIcon
import anystream.models.LibraryFilters
import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.models.MediaKind
import anystream.models.VideoResolution
import anystream.models.languageName
import anystream.presentation.audiobook.audiobookLabel
import anystream.presentation.books.bookLabel
import anystream.presentation.books.bookSorts
import anystream.presentation.library.WatchedFilter
import anystream.presentation.library.addedWithinLabel
import anystream.presentation.library.audiobookLabel
import anystream.presentation.library.bookLabel
import anystream.presentation.library.watchedFilter
import anystream.presentation.library.watchedFilters
import anystream.presentation.library.withWatched
import anystream.presentation.music.ALBUM_SORTS
import anystream.util.isDescending
import anystream.util.isFiltered
import anystream.util.withoutFilters
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Option
import org.jetbrains.compose.web.dom.Select
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

/** The [toolbar][LibraryToolbar] with the [chosen filters][ActiveFilters] below it. */
@Composable
internal fun LibraryControls(
    mediaKind: MediaKind,
    query: LibraryQuery,
    filters: LibraryFilters,
    onChange: (LibraryQuery) -> Unit,
) {
    LibraryToolbar(mediaKind, query, filters, onChange)
    ActiveFilters(mediaKind, query, filters, onChange)
}

/**
 * Order and filters of a library, in one line.
 *
 * @param resultLabel what the filters leave, like "16 movies".
 */
@Composable
internal fun LibraryToolbar(
    mediaKind: MediaKind,
    query: LibraryQuery,
    filters: LibraryFilters,
    onChange: (LibraryQuery) -> Unit,
    resultLabel: String? = null,
) {
    Div({
        classes("as-library-controls")
        attr("role", "group")
        attr("aria-label", "Sort and filter")
    }) {
        ControlSelect(
            label = "Sort by",
            options = LibrarySort.entries
                .filter { it.fits(mediaKind, filters) || it == query.sort }
                .map { it to it.labelOf(mediaKind) },
            selected = query.sort,
            onSelect = { onChange(query.copy(sort = it, descending = null)) },
        )
        IconButton(
            icon = if (query.isDescending) "bi-sort-down" else "bi-sort-up",
            label = if (query.isDescending) "Sort in ascending order" else "Sort in descending order",
        ) {
            val flipped = query.copy(descending = !query.isDescending)
            val usual = query.copy(descending = null)
            onChange(if (usual.isDescending == flipped.isDescending) usual else flipped)
        }
        val groups = filterGroups(mediaKind, query, filters)
        if (groups.isNotEmpty()) FilterButton(groups, resultLabel, onChange) { onChange(query.withoutFilters()) }
    }
}

/** Every chosen filter as a chip that takes it back. [actions] are for what can be done with all of them. */
@Composable
internal fun ActiveFilters(
    mediaKind: MediaKind,
    query: LibraryQuery,
    filters: LibraryFilters,
    onChange: (LibraryQuery) -> Unit,
    actions: @Composable () -> Unit = {},
) {
    if (!query.isFiltered) return
    Chips("Active filters") {
        filterGroups(mediaKind, query, filters).selected.forEach { option ->
            key(option.chipLabel) { RemovableChip(option.chipLabel) { onChange(option.toggled) } }
        }
        Button({
            classes("as-chip-action")
            type(ButtonType.Button)
            onClick { onChange(query.withoutFilters()) }
        }) { Text("Clear all") }
        actions()
    }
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

private val List<FilterGroup>.selected: List<FilterOption>
    get() = flatMap { it.options }.filter { it.isSelected }

/** Only those with something to choose. */
private fun filterGroups(
    mediaKind: MediaKind,
    query: LibraryQuery,
    filters: LibraryFilters,
): List<FilterGroup> {
    /** The address can have a value that isn't among [values], it stays visible. */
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
    // Older servers can't filter books by it.
    val hasWatched = if (isBook) filters.hasMoreFilters else mediaKind != MediaKind.MUSIC
    val watchedFilters = if (hasWatched) filters.watchedFilters(query.watchedFilter).mapNotNull { it.first } else emptyList()

    fun watchedLabel(filter: WatchedFilter) =
        when (mediaKind) {
            MediaKind.BOOK -> filter.bookLabel
            MediaKind.AUDIOBOOK -> filter.audiobookLabel
            else -> filter.label
        }
    val genreNames = filters.genres.associate { it.id to it.name }
    return listOf(
        group(
            title = if (isBook) "Progress" else "Watched",
            values = watchedFilters,
            selected = query.watchedFilter.takeIf { watchedFilters.isNotEmpty() },
            label = ::watchedLabel,
        ) { query.withWatched(it) },
        group("Genre", filters.genres.map { it.id }, query.genre, { genreNames[it] ?: "Genre" }) { query.copy(genre = it) },
        group("Decade", filters.decades, query.decade, { "${it}s" }) { query.copy(decade = it) },
        group("Age rating", filters.contentRatings, query.contentRating, { it }) { query.copy(contentRating = it) },
        group("Score", filters.minRatings, query.minRating, { "$it% or better" }, { "Score of $it% or better" }) {
            query.copy(minRating = it)
        },
        group("Resolution", filters.resolutions, query.resolution, VideoResolution::label) { query.copy(resolution = it) },
        group("Video", if (filters.hasHdr) listOf(true) else emptyList(), query.isHdr, { if (it) "HDR" else "No HDR" }) {
            query.copy(isHdr = it)
        },
        group(
            title = if (isBook) "Language" else "Audio",
            values = filters.audioLanguages,
            selected = query.audioLanguage,
            label = ::languageName,
            chipLabel = { if (isBook) languageName(it) else "${languageName(it)} audio" },
        ) { query.copy(audioLanguage = it) },
        group("Added", filters.addedWithin, query.addedWithin, ::addedWithinLabel, { "Added ${addedWithinLabel(it).lowercase()}" }) {
            query.copy(addedWithin = it)
        },
    ).filter { it.options.isNotEmpty() }
}

@Composable
private fun FilterButton(
    groups: List<FilterGroup>,
    resultLabel: String?,
    onChange: (LibraryQuery) -> Unit,
    onClear: () -> Unit,
) {
    FilterButton(count = groups.selected.size) { onClose ->
        FilterPanel(
            canClear = groups.selected.isNotEmpty(),
            onClear = onClear,
            doneLabel = if (resultLabel == null) "Done" else "Show $resultLabel",
            onClose = onClose,
        ) {
            groups.forEach { group ->
                key(group.title) {
                    H3 { Text(group.title) }
                    Chips(group.title) {
                        group.options.forEach { option ->
                            key(option.label) { ChoiceChip(option.label, option.isSelected) { onChange(option.toggled) } }
                        }
                    }
                }
            }
        }
    }
}

/** Opens the [panel], and shows how many filters are chosen there. */
@Composable
internal fun FilterButton(
    count: Int,
    panel: @Composable (onClose: () -> Unit) -> Unit,
) {
    var isOpen by remember { mutableStateOf(false) }
    Button({
        classes("as-btn-secondary", "as-toolbar-button")
        type(ButtonType.Button)
        attr("aria-haspopup", "dialog")
        attr("aria-expanded", isOpen.toString())
        attr("aria-label", if (count == 0) "Filter" else "Filter, $count active")
        onClick { isOpen = true }
    }) {
        BiIcon("bi-sliders")
        Span({ classes("as-toolbar-label") }) { Text("Filter") }
        if (count > 0) Span({ classes("as-filter-count") }) { Text(count.toString()) }
    }
    if (isOpen) panel { isOpen = false }
}

/**
 * At the side of the window, or at the bottom of a phone. Every choice is applied at once.
 *
 * @param groups each has an `h3` and its [Chips]
 */
@Composable
internal fun FilterPanel(
    canClear: Boolean,
    onClear: () -> Unit,
    doneLabel: String = "Done",
    onClose: () -> Unit,
    groups: @Composable () -> Unit,
) {
    DialogFrame("Filter", onClose, attrs = { classes("as-filter-panel") }) {
        Div({ classes("as-filter-header") }) {
            H2 { Text("Filter") }
            Button({
                classes("as-chip-action")
                type(ButtonType.Button)
                if (!canClear) disabled()
                onClick { onClear() }
            }) { Text("Clear all") }
        }
        Div({ classes("as-filter-groups") }) { groups() }
        Div({ classes("as-filter-footer") }) {
            Button({
                classes("as-btn-primary")
                type(ButtonType.Button)
                onClick { onClose() }
            }) { Text(doneLabel) }
        }
    }
}

private fun LibrarySort.fits(
    mediaKind: MediaKind,
    filters: LibraryFilters,
): Boolean =
    when {
        mediaKind == MediaKind.MUSIC -> this in ALBUM_SORTS
        mediaKind == MediaKind.BOOK || mediaKind == MediaKind.AUDIOBOOK -> this in filters.bookSorts()
        this == LibrarySort.RUNTIME -> mediaKind == MediaKind.MOVIE
        this == LibrarySort.MY_RATING -> filters.hasCollections
        this == LibrarySort.LAST_WATCHED -> filters.hasMoreFilters
        this == LibrarySort.EPISODE_ADDED -> filters.hasMoreFilters && mediaKind == MediaKind.TV
        else -> this != LibrarySort.ARTIST
    }

private fun LibrarySort.labelOf(mediaKind: MediaKind): String =
    when (mediaKind) {
        MediaKind.BOOK -> bookLabel
        MediaKind.AUDIOBOOK -> audiobookLabel
        else -> label
    }

private val LibrarySort.label: String
    get() = when (this) {
        LibrarySort.TITLE -> "Title"
        LibrarySort.ADDED -> "Date added"
        LibrarySort.RELEASED -> "Release date"
        LibrarySort.RATING -> "Score"
        LibrarySort.RUNTIME -> "Length"
        LibrarySort.MY_RATING -> "My rating"
        LibrarySort.LAST_WATCHED -> "Last watched"
        LibrarySort.EPISODE_ADDED -> "Newest episode"
        LibrarySort.ARTIST -> "Artist"
    }

@Composable
internal fun <T> ControlSelect(
    label: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    Label(attrs = { classes("as-library-select") }) {
        Span { Text(label) }
        Select({
            onChange { event -> event.value?.toIntOrNull()?.let { onSelect(options[it].first) } }
        }) {
            options.forEachIndexed { index, (_, name) ->
                Option(index.toString()) { Text(name) }
            }
            // The browser ignores the selected attribute of an option once the user has chosen it.
            val selectedIndex = options.indexOfFirst { it.first == selected }
            DisposableEffect(selectedIndex, options) {
                scopeElement.selectedIndex = selectedIndex
                onDispose { }
            }
        }
    }
}
