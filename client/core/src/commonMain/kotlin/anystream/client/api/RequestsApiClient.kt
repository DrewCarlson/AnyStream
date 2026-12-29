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
package anystream.client.api

import anystream.client.AnyStreamClientException
import anystream.models.LibraryId
import anystream.models.QualityProfileId
import anystream.models.RequestFilter
import anystream.models.RequestProblem
import anystream.models.UserId
import anystream.models.api.ApproveRequestsBody
import anystream.models.api.CreateRequestBody
import anystream.models.api.DenyRequestsBody
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MediaRequest
import anystream.models.api.Notification
import anystream.models.api.RequestError
import anystream.models.api.RequestOptions
import anystream.models.api.RequestReview
import anystream.models.api.RequestTarget
import anystream.models.api.RequestTargetBody
import anystream.models.api.RequestTitle
import anystream.models.api.RequestsCount
import anystream.models.api.RequestsResponse
import anystream.models.api.RequestsResult
import anystream.models.api.RequestsToReviewResponse
import anystream.models.api.SeenRequestsBody
import anystream.models.api.StopRequestsBody
import io.ktor.client.call.NoTransformationFoundException
import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLPathPart
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** The server could be asked, but it wasn't possible. */
class RequestsException(
    /** Null when only newer servers know it. */
    val problem: RequestProblem?,
) : Exception("Request: $problem")

/** What the user has requested, as far as the lists and badges need it. */
data class OwnRequests(
    val userId: UserId?,
    /** The newest ones first, not all of them. */
    val latest: List<MediaRequest>,
    /** Whether the user can request anything. */
    val canRequest: Boolean,
    /** Whether [latest] are all of them. */
    val isComplete: Boolean = true,
    /** Those with something that the user hasn't seen yet, the newest first. */
    val news: List<MediaRequest> = latest.toNews(),
)

private fun List<MediaRequest>.toNews(): List<MediaRequest> = filter { it.isUnseen }.distinctBy { it.id }.sortedByDescending { it.newsAt }

private val RETRY_START = 3.seconds
private val RETRY_MAX = 30.seconds

/** What users would like to have. Older servers have none of it. */
class RequestsApiClient(
    private val core: AnyStreamApiCore,
    private val notifications: Flow<Notification>,
) {
    private val _own = MutableStateFlow<OwnRequests?>(null)

    /** Null until the server has answered. Up to date during [keepNews]. */
    val own: StateFlow<OwnRequests?> = _own.asStateFlow()
    private val _news = MutableStateFlow<List<MediaRequest>>(emptyList())

    /** The own requests with something that the user hasn't seen yet, the newest first. Up to date during [keepNews]. */
    val news: StateFlow<List<MediaRequest>> = _news.asStateFlow()

    /** Emits once at the start, after each change of the own requests and after a new connection. */
    val changes: Flow<Unit> = changesOf { it is Notification.RequestsChanged }

    /** The same for the requests of all users, only for those who manage downloads. */
    val reviewChanges: Flow<Unit> = changesOf { it is Notification.RequestsToReviewChanged }

    private fun changesOf(isChange: (Notification) -> Boolean): Flow<Unit> =
        notifications
            .filter { isChange(it) || it is Notification.SessionReady || it is Notification.ResyncRequired }
            .map { }
            .onStart { emit(Unit) }

    /** Movies and shows that the user can request, and those that the library has. */
    suspend fun search(query: String): List<RequestTitle> =
        core.http
            .get("$REQUESTS/search") { parameter("query", query) }
            .checkRequest()
            .body()

    /** @param remoteId of a title that isn't in the library. */
    suspend fun getTitle(remoteId: String): MediaLookupResponse =
        core.http
            .get("$REQUESTS/titles/${remoteId.encodeURLPathPart()}")
            .checkRequest()
            .body()

    /** @param id the remote id, or the id of a title of the library. */
    suspend fun getOptions(id: String): RequestOptions =
        core.http
            .get("$REQUESTS/titles/${id.encodeURLPathPart()}/options")
            .checkRequest()
            .body()

    /** The present request when the user has asked for the same before. */
    suspend fun create(body: CreateRequestBody): MediaRequest =
        core.http
            .post(REQUESTS) { jsonBody(body) }
            .checkRequest()
            .body()

    /**
     * The own requests, the newest first.
     *
     * @param isUnseen whether only those with news that the user hasn't seen are needed.
     */
    suspend fun getOwn(
        cursor: String? = null,
        isUnseen: Boolean = false,
    ): RequestsResponse =
        core.http
            .get(REQUESTS) {
                parameter("cursor", cursor)
                if (isUnseen) parameter("unseen", true)
            }.checkRequest()
            .body()

    suspend fun get(id: Int): MediaRequest =
        core.http
            .get("$REQUESTS/$id")
            .checkRequest()
            .body()

    suspend fun withdraw(id: Int) {
        core.http.delete("$REQUESTS/$id").checkRequest()
        refreshNews()
    }

    /**
     * The user knows the news of these requests.
     *
     * @param until the latest [MediaRequest.newsAt] that was shown.
     */
    suspend fun markSeen(
        ids: Set<Int>,
        until: Instant,
    ) {
        if (ids.isEmpty()) return
        core.http.put("$REQUESTS/seen") { jsonBody(SeenRequestsBody(ids, until)) }.checkRequest()
        refreshNews()
    }

    /** What all users have asked for, only for those who manage downloads like everything below. */
    suspend fun getAll(
        filter: RequestFilter,
        cursor: String? = null,
    ): RequestsToReviewResponse =
        core.http
            .get("$REQUESTS/all") {
                parameter("state", filter.name)
                parameter("cursor", cursor)
            }.checkRequest()
            .body()

    /** How many requests need somebody. */
    suspend fun getCount(): Int =
        core.http
            .get("$REQUESTS/count")
            .checkRequest()
            .body<RequestsCount>()
            .waiting

    /** What an approval of the request, and of all others for the same, would mean. */
    suspend fun getReview(
        id: Int,
        libraryId: LibraryId? = null,
        qualityProfileId: QualityProfileId? = null,
    ): RequestReview =
        core.http
            .get("$REQUESTS/$id/review") {
                parameter("libraryId", libraryId?.value)
                parameter("qualityProfileId", qualityProfileId?.value)
            }.checkRequest()
            .body()

    /** The server looks for releases from then on. */
    suspend fun approve(body: ApproveRequestsBody): RequestsResult =
        core.http
            .post("$REQUESTS/approve") { jsonBody(body) }
            .checkRequest()
            .body()

    /** What to search for to choose a release by hand, see [AcquisitionsApiClient.downloadRelease]. Decides nothing. */
    suspend fun getTarget(body: RequestTargetBody): RequestTarget =
        core.http
            .post("$REQUESTS/target") { jsonBody(body) }
            .checkRequest()
            .body()

    suspend fun deny(body: DenyRequestsBody): RequestsResult =
        core.http
            .post("$REQUESTS/deny") { jsonBody(body) }
            .checkRequest()
            .body()

    /** The rest isn't downloaded anymore. */
    suspend fun stop(ids: Set<Int>): RequestsResult =
        core.http
            .post("$REQUESTS/stop") { jsonBody(StopRequestsBody(ids)) }
            .checkRequest()
            .body()

    /** Keeps [news] up to date for whoever is signed in, until it is cancelled. */
    suspend fun keepNews() {
        core.sessionManager.userFlow
            .map { it?.id }
            .distinctUntilChanged()
            .collectLatest { userId ->
                if (_own.value?.userId != userId) replace(null)
                if (userId != null) changes.conflate().collect { keepRefreshing() }
            }
    }

    /** Tries again until the server answers. What was known stays meanwhile. */
    private suspend fun keepRefreshing() {
        var pause = RETRY_START
        while (!refreshNews()) {
            delay(pause)
            pause = minOf(pause * 2, RETRY_MAX)
        }
    }

    /** @return false when it's worth another try. */
    private suspend fun refreshNews(): Boolean {
        val userId = core.sessionManager.fetchUser()?.id
        val own = try {
            loadOwn(userId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Older servers don't know them, and answer with the web client.
            return e is NoTransformationFoundException || (e as? AnyStreamClientException)?.response?.status in FINAL_ANSWERS
        }
        if (core.sessionManager.fetchUser()?.id == userId) replace(own)
        return true
    }

    private suspend fun loadOwn(userId: UserId?): OwnRequests {
        val page = getOwn()
        val isComplete = page.nextCursor == null
        // Something can happen to a request that is much older than the latest ones.
        val news = if (isComplete) page.requests else page.requests + getOwn(isUnseen = true).requests
        return OwnRequests(userId, page.requests, page.canRequest, isComplete, news.toNews())
    }

    private fun replace(own: OwnRequests?) {
        _own.value = own
        _news.value = own?.news.orEmpty()
    }

    private companion object {
        const val REQUESTS = "/api/requests"
        val FINAL_ANSWERS = setOf(HttpStatusCode.Unauthorized, HttpStatusCode.Forbidden, HttpStatusCode.NotFound)
    }
}

/** Throws a [RequestsException] when the server knows why something isn't possible. */
private suspend fun HttpResponse.checkRequest(): HttpResponse {
    if (status.isSuccess()) return this
    bodyAsText().readOrNull<RequestError>()?.let { throw RequestsException(it.problem) }
    orThrow()
    return this
}
