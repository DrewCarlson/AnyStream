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
import anystream.components.activity.BiIcon
import anystream.models.LibraryFilters
import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.models.MediaKind
import anystream.models.TagId
import anystream.presentation.books.bookLabel
import anystream.presentation.library.addedWithinLabel
import anystream.presentation.library.watchedFilter
import anystream.presentation.library.watchedFilters
import anystream.presentation.library.withWatched
import anystream.presentation.music.ALBUM_SORTS
import anystream.util.isDescending
import anystream.util.isFiltered
import anystream.util.withoutFilters
import org.jetbrains.compose.web.dom.*

/** Order and filters of a library. A chosen value stays visible when [filters] doesn't contain it. */
@Composable
internal fun LibraryControls(
    mediaKind: MediaKind,
    query: LibraryQuery,
    filters: LibraryFilters,
    onChange: (LibraryQuery) -> Unit,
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
                .map { it to if (mediaKind == MediaKind.BOOK) it.bookLabel else it.label },
            selected = query.sort,
            onSelect = { onChange(query.copy(sort = it, descending = null)) },
        )
        Button({
            classes("as-iconbtn", "as-library-direction")
            attr("type", "button")
            val label = if (query.isDescending) "Descending" else "Ascending"
            attr("aria-label", "$label, change direction")
            attr("title", label)
            onClick {
                val flipped = query.copy(descending = !query.isDescending)
                val usual = query.copy(descending = null)
                onChange(if (usual.isDescending == flipped.isDescending) usual else flipped)
            }
        }) { BiIcon(if (query.isDescending) "bi-sort-down" else "bi-sort-up") }
        if (mediaKind != MediaKind.MUSIC && mediaKind != MediaKind.BOOK) {
            ControlSelect(
                label = "Watched",
                options = filters.watchedFilters(query.watchedFilter),
                selected = query.watchedFilter,
                isFilter = true,
                onSelect = { onChange(query.withWatched(it)) },
            )
        }
        FilterSelect("Genre", filters.genres.map { it.id to it.name }, query.genre, TagId::value) {
            onChange(query.copy(genre = it))
        }
        FilterSelect("Decade", filters.decades.map { it to "${it}s" }, query.decade, { "${it}s" }) {
            onChange(query.copy(decade = it))
        }
        FilterSelect("Rating", filters.contentRatings.map { it to it }, query.contentRating, { it }) {
            onChange(query.copy(contentRating = it))
        }
        FilterSelect("Score", filters.minRatings.map { it to "$it% or better" }, query.minRating, { "$it% or better" }) {
            onChange(query.copy(minRating = it))
        }
        FilterSelect("Resolution", filters.resolutions.map { it to it.label }, query.resolution, { it.label }) {
            onChange(query.copy(resolution = it))
        }
        FileFilters(query, filters, onChange)
        FilterSelect("Added", filters.addedWithin.map { it to addedWithinLabel(it) }, query.addedWithin, ::addedWithinLabel) {
            onChange(query.copy(addedWithin = it))
        }
        if (query.isFiltered) {
            Button({
                classes("as-library-clear")
                attr("type", "button")
                onClick { onChange(query.withoutFilters()) }
            }) {
                BiIcon("bi-x-lg")
                Text("Clear filters")
            }
        }
    }
}

private fun LibrarySort.fits(
    mediaKind: MediaKind,
    filters: LibraryFilters,
): Boolean =
    when {
        mediaKind == MediaKind.MUSIC || mediaKind == MediaKind.BOOK -> this in ALBUM_SORTS
        this == LibrarySort.RUNTIME -> mediaKind == MediaKind.MOVIE
        this == LibrarySort.MY_RATING -> filters.hasCollections
        this == LibrarySort.LAST_WATCHED -> filters.hasMoreFilters
        this == LibrarySort.EPISODE_ADDED -> filters.hasMoreFilters && mediaKind == MediaKind.TV
        else -> this != LibrarySort.ARTIST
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

/** Hidden when there is nothing to choose. */
@Composable
internal fun <T : Any> FilterSelect(
    label: String,
    options: List<Pair<T, String>>,
    selected: T?,
    unknownLabel: (T) -> String,
    onSelect: (T?) -> Unit,
) {
    val unknown = selected?.takeIf { value -> options.none { it.first == value } }
    if (options.isEmpty() && unknown == null) return
    ControlSelect(
        label = label,
        options = listOf(null to "All") + options + listOfNotNull(unknown?.let { it to unknownLabel(it) }),
        selected = selected,
        isFilter = true,
        onSelect = onSelect,
    )
}

@Composable
internal fun <T> ControlSelect(
    label: String,
    options: List<Pair<T, String>>,
    selected: T,
    isFilter: Boolean = false,
    onSelect: (T) -> Unit,
) {
    Label(attrs = {
        classes("as-library-select")
        if (isFilter && selected != null) classes("active")
    }) {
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
