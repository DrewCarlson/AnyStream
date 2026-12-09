/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.presentation.search

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.api.SearchResponse
import anystream.presentation.core.Presenter
import anystream.presentation.media.WatchedChanges
import anystream.presentation.media.applyTo
import anystream.presentation.search.SearchScreenModel.State
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds

private val SEARCH_DEBOUNCE = 320.milliseconds

/** Results of each kind. */
private const val SEARCH_LIMIT = 30

data class SearchScreenProps(
    val session: SearchSession,
    val changes: WatchedChanges,
)

/** What the user searches for and the last outcome, kept while other screens are open. */
@Stable
class SearchSession {
    internal var query by mutableStateOf("")
        private set
    internal var outcome by mutableStateOf<Outcome?>(null)

    internal fun changeQuery(newQuery: String) {
        query = newQuery
        // A new search should not start from the results of the one that was cleared.
        if (newQuery.isBlank()) outcome = null
    }

    internal data class Outcome(
        val query: String,
        val state: State,
        val revision: Int,
    )
}

@SingleIn(AppScope::class)
@Inject
class SearchScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<SearchScreenProps, SearchScreenModel> {
    @Composable
    override fun model(props: SearchScreenProps): SearchScreenModel {
        val session = props.session
        val query = session.query.trim()
        val outcome = session.outcome
        val isSearching = query.isNotEmpty() && outcome?.query != query

        // Also when coming back, as titles may have been watched in between.
        // Without clearing the outcome the results stay visible, also when loading them again fails.
        val changes = props.changes
        LaunchedEffect(session, changes.settledRevision) {
            val current = session.outcome
            if (current == null || current.state is State.LoadingFailed) return@LaunchedEffect
            val revision = changes.revision
            val state = search(current.query, onRetry = {})
            if (state is State.LoadingFailed || session.outcome !== current) return@LaunchedEffect
            session.outcome = current.copy(state = state, revision = revision)
        }

        LaunchedEffect(session, query, isSearching) {
            if (!isSearching) return@LaunchedEffect
            delay(SEARCH_DEBOUNCE)
            val revision = changes.revision
            session.outcome = SearchSession.Outcome(query, search(query, onRetry = { session.outcome = null }), revision)
        }

        return SearchScreenModel(
            query = session.query,
            state = when {
                query.isEmpty() -> State.Idle

                // Results stay visible while the query is refined.
                outcome != null && (!isSearching || outcome.state is State.Loaded) -> outcome.state.with(changes.since(outcome.revision))

                else -> State.Loading
            },
            isSearching = isSearching,
            onQueryChanged = session::changeQuery,
            onChange = changes::submit,
            message = changes.message,
            onMessageShown = { changes.message = null },
        )
    }

    private suspend fun search(
        query: String,
        onRetry: () -> Unit,
    ): State {
        return try {
            val results = client.library.search(query, limit = SEARCH_LIMIT)
            if (results.hasResult()) State.Loaded(results) else State.NoResults(query)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            State.LoadingFailed(onRetry)
        }
    }

    private fun State.with(changes: List<WatchedChanges.Entry>): State {
        if (this !is State.Loaded || changes.isEmpty()) return this
        return State.Loaded(
            SearchResponse(
                movies = results.movies,
                tvShows = results.tvShows,
                episodes = results.episodes,
                mediaLink = results.mediaLink,
                userStates = changes.applyTo(results.userStates),
                people = results.people,
                collections = results.collections,
                music = results.music,
                audiobooks = results.audiobooks,
                books = results.books,
            ),
        )
    }
}
