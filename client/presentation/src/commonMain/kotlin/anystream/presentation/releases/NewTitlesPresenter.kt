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
package anystream.presentation.releases

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.api.WantedLookupResult
import anystream.presentation.core.Presenter
import anystream.presentation.server.acquisitionExplanation
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope

private const val MAX_NEW_TITLES = 18

data class NewTitlesProps(
    /** Null as long as there are no results of the libraries, which come first. */
    val query: String?,
    /** The titles that were found in the libraries. */
    val foundIds: Set<MetadataId>,
)

class NewTitlesModel(
    /** Null as long as it isn't known. */
    val titles: List<NewTitle>?,
    val isSearching: Boolean,
    /** Why the metadata provider couldn't be asked. */
    val failure: String?,
    val onRetry: () -> Unit,
)

class NewTitle(
    val kind: MediaKind,
    val title: String,
    val year: Int?,
    val posterUrl: String?,
    val remoteId: String,
    /** Set when the server knows it already, but has no file of it. */
    val metadataId: MetadataId?,
)

/** Movies and shows that aren't in a library, for those who can add them. */
@SingleIn(AppScope::class)
@Inject
class NewTitlesPresenter(
    private val client: AnyStreamClient,
) : Presenter<NewTitlesProps, NewTitlesModel> {
    private class Answer(
        val query: String,
        val results: List<WantedLookupResult>,
    )

    @Composable
    override fun model(props: NewTitlesProps): NewTitlesModel {
        var answer by remember { mutableStateOf<Answer?>(null) }
        var failure by remember { mutableStateOf<String?>(null) }
        var isSearching by remember { mutableStateOf(false) }
        var attempt by remember { mutableIntStateOf(0) }
        val query = props.query
        LaunchedEffect(query, attempt) {
            failure = null
            isSearching = false
            if (query == null) {
                answer = null
                return@LaunchedEffect
            }
            if (answer?.query == query) return@LaunchedEffect
            isSearching = true
            // Titles for something else would look like results.
            answer = null
            try {
                answer = Answer(query, lookUp(query))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Users with an age limit never can, so they aren't told.
                if ((e as? AnyStreamClientException)?.response?.status == HttpStatusCode.Forbidden) {
                    answer = Answer(query, emptyList())
                } else {
                    failure = e.acquisitionExplanation()
                }
            }
            isSearching = false
        }
        return NewTitlesModel(
            titles = answer?.results?.filter { !it.hasFiles && it.metadataId !in props.foundIds }?.take(MAX_NEW_TITLES)?.map { result ->
                NewTitle(
                    kind = result.mediaKind,
                    title = result.title,
                    year = result.year,
                    posterUrl = result.posterUrl,
                    remoteId = result.remoteId,
                    metadataId = result.metadataId,
                )
            },
            isSearching = isSearching,
            failure = failure,
            onRetry = { attempt += 1 },
        )
    }

    /** Both kinds next to each other, and only those that there is a library for. */
    private suspend fun lookUp(query: String): List<WantedLookupResult> =
        supervisorScope {
            val kinds = client.acquisitions
                .getLibraries()
                .map { it.mediaKind }
                .filter { it == MediaKind.MOVIE || it == MediaKind.TV }
                .distinct()
            val found = kinds.map { kind -> async { client.acquisitions.lookUp(query, kind) } }.awaitAll()
            val longest = found.maxOfOrNull { it.size } ?: 0
            (0..<longest).flatMap { index -> found.mapNotNull { it.getOrNull(index) } }
        }
}
