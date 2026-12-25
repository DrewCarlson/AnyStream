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
import anystream.client.AnyStreamClientException
import anystream.components.EmptyState
import anystream.components.PosterGridSkeleton
import anystream.components.SectionHeader
import anystream.components.media.*
import anystream.components.rememberContextMenuState
import anystream.models.TagId
import anystream.models.api.PersonResponse
import anystream.state.PlaybackEndEffect
import anystream.state.rememberWatchStates
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import org.jetbrains.compose.web.dom.*

private sealed interface PersonState {
    data object Loading : PersonState

    data object NotFound : PersonState

    data object Failed : PersonState

    /** Every load is another object. */
    class Loaded(
        val response: PersonResponse,
    ) : PersonState
}

@Composable
fun PersonScreen(id: TagId) {
    val client = LocalAnyStreamClient.current
    key(id) {
        var reloads by remember { mutableStateOf(0) }
        val state by produceState<PersonState>(PersonState.Loading, reloads) {
            val loaded = value as? PersonState.Loaded
            value = loaded ?: PersonState.Loading
            value = try {
                PersonState.Loaded(client.library.getPerson(id))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val status = (e as? AnyStreamClientException)?.response?.status
                loaded ?: if (status == HttpStatusCode.NotFound) PersonState.NotFound else PersonState.Failed
            }
        }
        when (val current = state) {
            PersonState.Loading -> PersonSkeleton()

            PersonState.NotFound -> MediaPageError(
                title = "This person isn't available",
                message = "No titles in your library feature this person.",
                onRetry = null,
            )

            PersonState.Failed -> MediaPageError("Couldn't load this person", "Check your connection and try again.") { reloads++ }

            is PersonState.Loaded -> PersonPage(current, onRefresh = { reloads++ })
        }
    }
}

@Composable
private fun PersonPage(
    state: PersonState.Loaded,
    onRefresh: () -> Unit,
) {
    val response = state.response
    val states = rememberWatchStates(response.userStates, load = state, onChanged = onRefresh)
    val menu = rememberContextMenuState()
    PlaybackEndEffect(onRefresh)
    Div({ classes("as-media-page", "as-media-page-plain") }) {
        Section({ classes("as-media-hero") }) {
            MediaBackButton()
            Div({ classes("as-person-header") }) {
                PersonImage(response.person)
                Div {
                    H1 { Text(response.person.name) }
                    P({ classes("as-media-muted") }) { Text(response.summary()) }
                }
            }
        }
        Div({ classes("as-person-titles") }) {
            if (response.movies.isEmpty() && response.tvShows.isEmpty()) {
                EmptyState("bi-film", "No titles with ${response.person.name} in your library")
            }
            if (response.movies.isNotEmpty()) {
                SectionHeader("Movies")
                Div({ classes("as-poster-grid") }) {
                    response.movies.forEach { TitleCard(it.id, it.title, response.part(it.id, it.releaseYear), states, menu) }
                }
            }
            if (response.tvShows.isNotEmpty()) {
                SectionHeader("Shows")
                Div({ classes("as-poster-grid") }) {
                    response.tvShows.forEach { TitleCard(it.id, it.name, response.part(it.id, it.releaseYear), states, menu) }
                }
            }
        }
    }
    menu.Render()
}

@Composable
private fun PersonSkeleton() {
    Div({
        classes("as-media-page", "as-media-page-plain")
        attr("role", "status")
        attr("aria-label", "Loading person")
    }) {
        Section({ classes("as-media-hero") }) {
            MediaBackButton()
            Div({ classes("as-person-header") }) {
                Div({ classes("as-media-person-image", "as-shimmer") })
                Div({ classes("as-media-heading-loading") }) { repeat(2) { Div({ classes("as-skeleton-line") }) } }
            }
        }
        Div({ classes("as-person-titles") }) { PosterGridSkeleton() }
    }
}
