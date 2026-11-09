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
package anystream.screens

import androidx.compose.runtime.*
import anystream.LocalAnyStreamClient
import anystream.models.MetadataId
import anystream.models.api.SearchResponse
import anystream.screens.settings.library.SectionLabel
import app.softwork.routingcompose.Router
import io.ktor.http.Url
import kotlinx.browser.window
import kotlinx.coroutines.delay
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.autoFocus
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*

@Composable
fun SearchScreen() {
    val client = LocalAnyStreamClient.current
    val router = Router.current

    // Seed local state from the `?q=` URL parameter on mount (handoff from
    // topbar), then manage our own state so this screen and the topbar
    // search box are fully independent.
    var query by remember {
        val initial = runCatching {
            Url(window.location.href).parameters["q"].orEmpty()
        }.getOrDefault("")
        mutableStateOf(initial)
    }
    // Strip the query param from the address bar so refreshes don't re-apply
    // a stale query and bookmarks land on a clean `/search`.
    LaunchedEffect(Unit) {
        if (window.location.search.isNotEmpty()) {
            window.history.replaceState(null, "", "/search")
        }
    }

    val debounced by produceState(query, query) {
        delay(320)
        value = query
    }
    val trimmed = query.trim()

    val response by produceState<SearchResponse?>(null, debounced) {
        val q = debounced.trim()
        value = if (q.isEmpty()) {
            null
        } else {
            runCatching { client.library.search(q) }.getOrNull()
        }
    }

    Div({ classes("as-search-page") }) {
        SearchPageInput(
            value = query,
            onChange = { query = it },
            onClear = { query = "" },
        )

        if (trimmed.isEmpty()) {
            EmptyBrowse(onSelectQuery = { query = it })
        } else {
            val matches = response?.let { collectMatches(it) }.orEmpty()
            val top = matches.firstOrNull()
            if (top != null) {
                TopResultCard(
                    entry = top,
                    onOpen = { router.navigate("/media/${top.id.value}") },
                )
                SectionLabel("In your library (${matches.size})")
                Div({ classes("as-search-grid") }) {
                    matches.forEach { entry ->
                        PosterTile(
                            entry = entry,
                            onClick = { router.navigate("/media/${entry.id.value}") },
                        )
                    }
                }
                RequestPrompt(query = trimmed)
            } else {
                NoMatches(query = trimmed)
            }
        }
    }
}

@Composable
private fun SearchPageInput(
    value: String,
    onChange: (String) -> Unit,
    onClear: () -> Unit,
) {
    Div({ classes("as-search-input-wrap") }) {
        Div({ classes("as-search-input-inner") }) {
            I({ classes("bi", "bi-search", "as-search-input-icon") })
            Input(InputType.Text) {
                value(value)
                placeholder("Search your library, or request something new…")
                classes("as-search-input-field")
                autoFocus()
                onInput { onChange(it.value) }
            }
            if (value.isNotEmpty()) {
                A(attrs = {
                    classes("as-iconbtn")
                    onClick { onClear() }
                }) { I({ classes("bi", "bi-x-lg") }) }
            }
        }
    }
}

@Composable
private fun EmptyBrowse(onSelectQuery: (String) -> Unit) {
    /*SectionLabel("Trending searches")
    Div({ classes("as-search-chip-row") }) {
        TRENDING_QUERIES.forEach { term ->
            Button(attrs = {
                classes("as-search-chip")
                onClick { onSelectQuery(term) }
            }) { Text(term) }
        }
    }*/
    Text("")

    /*SectionLabel("Browse by genre")
    Div({ classes("as-search-genre-grid") }) {
        GENRES.forEachIndexed { index, genre ->
            val hueA = (index * 36) % 360
            val hueB = (index * 36 + 40) % 360
            Div({
                classes("as-search-genre-tile")
                style {
                    background("linear-gradient(135deg, hsl($hueA 45% 30%), hsl($hueB 55% 18%))")
                }
            }) { Text(genre) }
        }
    }*/
}

@Composable
private fun SectionLabel(text: String) {
    H3({ classes("as-search-section") }) { Text(text) }
}

@Composable
private fun TopResultCard(
    entry: MediaEntry,
    onOpen: () -> Unit,
) {
    SectionLabel("Top result")
    Div({
        classes("as-search-top-result")
        onClick { onOpen() }
    }) {
        Img(src = "/api/image/${entry.id.value}/poster.jpg?width=240") {
            classes("as-search-top-poster")
            attr("loading", "lazy")
        }
        Div({ classes("flex-grow-1") }) {
            H2({ classes("as-search-top-title") }) { Text(entry.title) }
            Div({ classes("as-search-top-meta") }) {
                Text(
                    listOfNotNull(
                        entry.year,
                        entry.subtitle,
                    ).joinToString(" · "),
                )
            }
            if (entry.overview.isNotBlank()) {
                P({ classes("as-search-top-overview") }) { Text(entry.overview) }
            }
        }
    }
}

@Composable
private fun PosterTile(
    entry: MediaEntry,
    onClick: () -> Unit,
) {
    Div({
        classes("as-search-tile")
        onClick { onClick() }
    }) {
        Img(src = "/api/image/${entry.id.value}/poster.jpg?width=320") {
            classes("as-search-tile-poster")
            attr("loading", "lazy")
        }
        Div({ classes("as-search-tile-title") }) { Text(entry.title) }
        if (entry.year != null) {
            Div({ classes("as-search-tile-sub") }) { Text(entry.year) }
        }
    }
}

@Composable
private fun RequestPrompt(query: String) {
    Div({ classes("as-search-request") }) {
        Div({ classes("as-search-request-icon") }) {
            I({ classes("bi", "bi-stars") })
        }
        Div({ classes("flex-grow-1") }) {
            Div({ classes("as-search-request-title") }) {
                Text("Can't find what you're looking for?")
            }
            Div({ classes("as-search-request-body") }) {
                Text("Request \"$query\" and AnyStream will find and download it to your library.")
            }
        }
        Button(attrs = {
            classes("as-btn-primary")
        }) {
            I({ classes("bi", "bi-plus-lg", "me-2") })
            Text("Request")
        }
    }
}

@Composable
private fun NoMatches(query: String) {
    Div({ classes("as-search-no-matches") }) {
        H2({ classes("as-search-no-matches-title") }) { Text("No matches in your library") }
        P({ classes("as-search-no-matches-body") }) {
            Text("But AnyStream can find \"$query\" and download it for you.")
        }
        Button(attrs = { classes("as-btn-primary") }) {
            I({ classes("bi", "bi-plus-lg", "me-2") })
            Text("Request \"$query\"")
        }
    }
}

private data class MediaEntry(
    val id: MetadataId,
    val title: String,
    val year: String?,
    val subtitle: String?,
    val overview: String,
)

private fun collectMatches(response: SearchResponse): List<MediaEntry> {
    val movies = response.movies.map { movie ->
        MediaEntry(
            id = movie.id,
            title = movie.title,
            year = movie.releaseYear,
            subtitle = null,
            overview = movie.overview,
        )
    }
    val shows = response.tvShows.map { result ->
        val year = result.tvShow.firstAirDate
            ?.toLocalDateTime(TimeZoneContext.System.currentTimeZone())
            ?.year
            ?.toString()
        MediaEntry(
            id = result.tvShow.id,
            title = result.tvShow.name,
            year = year,
            subtitle = "${result.seasonCount} " +
                if (result.seasonCount == 1) "season" else "seasons",
            overview = result.tvShow.overview,
        )
    }
    return movies + shows
}
