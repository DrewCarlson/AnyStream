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
import anystream.models.MetadataId
import anystream.models.api.SearchResponse
import app.softwork.routingcompose.Router
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.compose.web.css.percent
import org.jetbrains.compose.web.css.width
import org.jetbrains.compose.web.dom.*

sealed class SearchDropdownState {
    data object Loading : SearchDropdownState()

    data class Results(
        val response: SearchResponse,
    ) : SearchDropdownState()

    data object Empty : SearchDropdownState()
}

@Composable
fun SearchDropdown(
    state: SearchDropdownState,
    query: String,
    onSeeAll: () -> Unit,
    onPick: () -> Unit,
    onRequest: () -> Unit,
) {
    Div({ classes("as-search-dropdown") }) {
        when (state) {
            SearchDropdownState.Loading -> LoadingState()

            SearchDropdownState.Empty -> EmptyState(query, onRequest)

            is SearchDropdownState.Results -> ResultsState(
                response = state.response,
                query = query,
                onSeeAll = onSeeAll,
                onPick = onPick,
            )
        }
    }
}

@Composable
private fun LoadingState() {
    Div({
        classes("d-flex", "flex-column")
    }) {
        repeat(3) { i ->
            Div({ classes("as-search-row") }) {
                Div({ classes("as-search-poster-skel", "as-shimmer") })
                Div({ classes("flex-grow-1") }) {
                    Div({
                        classes("as-shimmer", "as-search-skel-line")
                        style {
                            width((70 - i * 10).percent)
                        }
                    })
                    Div({
                        classes("as-shimmer", "as-search-skel-line", "small")
                        style { width(45.percent) }
                    })
                }
            }
        }
        Div({ classes("as-search-loading-footer") }) {
            Div({ classes("as-search-spinner") })
            Span { Text("Searching your library…") }
        }
    }
}

@Composable
private fun EmptyState(
    query: String,
    onRequest: () -> Unit,
) {
    Div({ classes("as-search-empty") }) {
        Div({ classes("as-search-empty-icon") }) {
            I({ classes("bi", "bi-search") })
        }
        Div({ classes("as-search-empty-title") }) {
            Text("No results for \"$query\"")
        }
        Div({ classes("as-search-empty-body") }) {
            Text("Try another title, or request it and AnyStream will fetch it for you.")
        }
        Button(attrs = {
            classes("as-search-request-btn")
            onClick { onRequest() }
        }) {
            I({ classes("bi", "bi-plus-lg") })
            Span({ classes("ms-2") }) { Text("Request \"${truncate(query, 22)}\"") }
        }
    }
}

@Composable
private fun ResultsState(
    response: SearchResponse,
    query: String,
    onSeeAll: () -> Unit,
    onPick: () -> Unit,
) {
    val router = Router.current
    Div({
        classes("as-search-section-label")
    }) { Text("In your library") }

    response.movies.take(6).forEach { movie ->
        val year = movie.releaseDate
            ?.toLocalDateTime(TimeZoneContext.System.currentTimeZone())
            ?.year
            ?.toString()
        ResultRow(
            id = movie.id,
            title = movie.title,
            kindLabel = "Movie",
            year = year,
            genre = null,
            accentKind = false,
            query = query,
            onClick = {
                router.navigate("/media/${movie.id.value}")
                onPick()
            },
        )
    }
    response.tvShows.take(6).forEach { result ->
        val year = result.tvShow.firstAirDate
            ?.toLocalDateTime(TimeZoneContext.System.currentTimeZone())
            ?.year
            ?.toString()
        ResultRow(
            id = result.tvShow.id,
            title = result.tvShow.name,
            kindLabel = "Series",
            year = year,
            genre = null,
            accentKind = true,
            query = query,
            onClick = {
                router.navigate("/media/${result.tvShow.id.value}")
                onPick()
            },
        )
    }

    A(attrs = {
        classes("as-search-see-all")
        onClick { onSeeAll() }
    }) {
        Text("See all results for \"${truncate(query, 30)}\"")
        I({ classes("bi", "bi-arrow-right", "ms-2") })
    }
}

@Composable
private fun ResultRow(
    id: MetadataId,
    title: String,
    kindLabel: String,
    year: String?,
    genre: String?,
    accentKind: Boolean,
    query: String,
    onClick: () -> Unit,
) {
    A(attrs = {
        classes("as-search-row", "clickable")
        onClick { onClick() }
    }) {
        Img(src = "/api/image/${id.value}/poster.jpg?width=180") {
            classes("as-search-poster")
            attr("loading", "lazy")
        }
        Div({
            classes("flex-grow-1")
            style { property("min-width", "0") }
        }) {
            Div({ classes("as-search-row-title") }) {
                HighlightedText(title, query)
            }
            Div({ classes("as-search-row-meta") }) {
                Span({
                    classes("as-search-kind")
                    if (accentKind) classes("series")
                }) { Text(kindLabel) }
                if (year != null) {
                    Span { Text("·") }
                    Span { Text(year) }
                }
                if (genre != null) {
                    Span { Text("·") }
                    Span { Text(genre) }
                }
            }
        }
        I({
            classes("bi", "bi-chevron-right", "as-search-row-chevron")
        })
    }
}

@Composable
private fun HighlightedText(
    text: String,
    query: String,
) {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) {
        Text(text)
        return
    }
    val idx = text.lowercase().indexOf(trimmed.lowercase())
    if (idx < 0) {
        Text(text)
        return
    }
    val before = text.substring(0, idx)
    val match = text.substring(idx, idx + trimmed.length)
    val after = text.substring(idx + trimmed.length)
    if (before.isNotEmpty()) Text(before)
    Span({ classes("as-search-highlight") }) { Text(match) }
    if (after.isNotEmpty()) Text(after)
}

private fun truncate(
    text: String,
    max: Int,
): String {
    return if (text.length > max) text.take(max) + "…" else text
}
