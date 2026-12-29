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
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.client.api.RequestsException
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.RequestProblem
import anystream.models.RequestProgress
import anystream.models.api.MediaRequest
import anystream.models.api.RequestTitle
import anystream.models.api.WantedLookupResult
import anystream.presentation.core.Presenter
import anystream.presentation.requests.shortStatus
import anystream.presentation.server.acquisitionExplanation
import anystream.routing.Routes
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.client.call.NoTransformationFoundException
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.supervisorScope
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val MAX_NEW_TITLES = 18
private const val MIN_LETTERS = 3

/** The libraries were only searched some time after the last key, so together it's about a second. */
private val NEW_TITLES_DELAY = 700.milliseconds

/** The server allows a number of searches in a minute. */
private val TOO_MANY_DELAY = 10.seconds

data class NewTitlesProps(
    /** Null as long as there are no results of the libraries, which come first. */
    val query: String?,
    /** The titles that were found in the libraries. */
    val foundIds: Set<MetadataId>,
    /** Who can add titles sees all of them, everybody else what they can request. */
    val source: NewTitlesSource = NewTitlesSource.METADATA_PROVIDER,
    val session: NewTitlesSession? = null,
)

enum class NewTitlesSource {
    /** Only for those who manage downloads. */
    METADATA_PROVIDER,
    REQUESTS,
}

/** The last answer, kept while other pages are open. */
@Stable
class NewTitlesSession {
    internal var answer by mutableStateOf<Answer?>(null)

    internal class Answer(
        val query: String,
        val results: List<NewTitle>,
    )
}

data class NewTitlesModel(
    /** Null as long as it isn't known. */
    val titles: List<NewTitle>?,
    val isSearching: Boolean,
    /** Why the metadata provider couldn't be asked. */
    val failure: String?,
    val onRetry: () -> Unit,
) {
    /** Whether there is nothing to show, also not that something is loading. */
    val isEmpty: Boolean get() = titles.isNullOrEmpty() && !isSearching && failure == null
}

data class NewTitle(
    val kind: MediaKind,
    val title: String,
    val year: Int?,
    val posterUrl: String?,
    val remoteId: String,
    /** Set when the server knows it already, but has no file of it. */
    val metadataId: MetadataId?,
    /** How far the request of the user is, in place of the year. */
    val status: String? = null,
) {
    val route: Routes get() = metadataId?.let(Routes::Details) ?: Routes.NewTitle(remoteId)
}

/** Movies and shows that aren't in a library. */
@SingleIn(AppScope::class)
@Inject
class NewTitlesPresenter(
    private val client: AnyStreamClient,
) : Presenter<NewTitlesProps, NewTitlesModel> {
    @Composable
    override fun model(props: NewTitlesProps): NewTitlesModel {
        val session = remember(props.session) { props.session ?: NewTitlesSession() }
        var failure by remember { mutableStateOf<String?>(null) }
        var isSearching by remember { mutableStateOf(false) }
        var attempt by remember { mutableIntStateOf(0) }
        val isForRequests = props.source == NewTitlesSource.REQUESTS
        val own by client.requests.own.collectAsState()
        // Nothing appears for users who can't request anything.
        val canSearch = !isForRequests || own?.canRequest == true
        val query = props.query?.takeIf { canSearch && (!isForRequests || it.trim().length >= MIN_LETTERS) }
        LaunchedEffect(session, query, props.source, attempt) {
            failure = null
            isSearching = false
            if (query == null) {
                // What was found stays while the libraries are searched again for the same.
                if (props.query != null) session.answer = null
                return@LaunchedEffect
            }
            if (session.answer?.query == query) return@LaunchedEffect
            isSearching = true
            // Titles for something else would look like results.
            session.answer = null
            if (isForRequests) delay(NEW_TITLES_DELAY)
            try {
                session.answer = NewTitlesSession.Answer(query, find(query, props.source))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (e.isRefused) {
                    session.answer = NewTitlesSession.Answer(query, emptyList())
                } else {
                    failure = e.acquisitionExplanation()
                }
            }
            isSearching = false
        }
        val answer = session.answer?.takeIf { it.query == query }
        return NewTitlesModel(
            titles = remember(answer, props.foundIds, own) {
                answer
                    ?.results
                    ?.filter { it.metadataId == null || it.metadataId !in props.foundIds }
                    ?.take(MAX_NEW_TITLES)
                    ?.map { title ->
                        // It can have been requested or withdrawn since then.
                        val request = own?.latest?.find { it.remoteId == title.remoteId }
                        if (request == null && own?.isComplete != true) title else title.copy(status = request?.searchStatus)
                    }
            },
            isSearching = isSearching,
            failure = failure,
            onRetry = { attempt += 1 },
        )
    }

    private suspend fun find(
        query: String,
        source: NewTitlesSource,
    ): List<NewTitle> =
        when (source) {
            NewTitlesSource.METADATA_PROVIDER -> {
                lookUp(query).filterNot { it.hasFiles }.map { result ->
                    NewTitle(result.mediaKind, result.title, result.year, result.posterUrl, result.remoteId, result.metadataId)
                }
            }

            NewTitlesSource.REQUESTS -> {
                search(query).filterNot { it.hasFiles }.map { result ->
                    NewTitle(
                        kind = result.mediaKind,
                        title = result.title,
                        year = result.year,
                        posterUrl = result.posterUrl,
                        remoteId = result.remoteId,
                        metadataId = result.metadataId,
                        status = result.request?.searchStatus,
                    )
                }
            }
        }

    /** After too many searches it waits until the server answers again. */
    private suspend fun search(query: String): List<RequestTitle> {
        while (true) {
            try {
                return client.requests.search(query)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!e.isTooMany) throw e
                delay(TOO_MANY_DELAY)
            }
        }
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

/** Not for what is over, then the year says more. */
private val MediaRequest.searchStatus: String? get() = shortStatus.takeIf { progress != RequestProgress.ENDED }

/** Users with an age limit can't ask the metadata provider, and older servers know no requests. Nobody has to be told. */
private val Throwable.isRefused: Boolean
    get() {
        val status = (this as? AnyStreamClientException)?.response?.status
        return status == HttpStatusCode.Forbidden || this is NoTransformationFoundException
    }

private val Throwable.isTooMany: Boolean
    get() = (this as? RequestsException)?.problem == RequestProblem.TOO_MANY ||
        (this as? AnyStreamClientException)?.response?.status == HttpStatusCode.TooManyRequests
