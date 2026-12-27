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
package anystream.client.api

import anystream.client.AnyStreamClientException
import anystream.models.ProblemType
import anystream.models.UserId
import anystream.models.api.ProblemAnswerBody
import anystream.models.api.ProblemReportBody
import anystream.models.api.ProblemReportsCount
import anystream.models.api.ProblemReportsResponse
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode.Companion.MethodNotAllowed
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.TooManyRequests
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private val COUNT_INTERVAL = 5.minutes

/** Going from one page to the next doesn't ask again. */
private val COUNT_TIMEOUT = 5.seconds

enum class ReportProblemResult {
    SENT,

    /** The user has reported enough for a day. */
    TOO_MANY,

    /** The title is gone, or the server is too old. */
    NOT_FOUND,
}

/** Problems that viewers report, and those who manage the libraries solve. */
class ProblemsApiClient(
    private val core: AnyStreamApiCore,
) {
    private val knownCount = MutableStateFlow<Int?>(null)
    private val _openCount = MutableStateFlow(0)

    /** Whose reports were counted last. */
    private var countedFor: UserId? = null

    /** Up to date during [keepOpenCount]. */
    val openCount: StateFlow<Int> = _openCount.asStateFlow()

    /**
     * How many reports are open, which only the server tells those who manage the libraries. Asks for it as long as somebody
     * collects it. Null while it isn't known, the last number stays while the connection is lost.
     */
    val openReports: StateFlow<Int?> by lazy {
        channelFlow<Int?> {
            forgetOthers(core.sessionManager.fetchUser()?.id)
            launch { keepOpenCount() }
            knownCount.collect { send(it) }
        }.stateIn(core.scope, SharingStarted.WhileSubscribed(COUNT_TIMEOUT, replayExpiration = Duration.ZERO), null)
    }

    suspend fun report(body: ProblemReportBody): ReportProblemResult {
        val response = core.http.post("/api/problems") {
            contentType(ContentType.Application.Json)
            setBody(body)
        }
        return when (response.status) {
            TooManyRequests -> {
                ReportProblemResult.TOO_MANY
            }

            NotFound, MethodNotAllowed -> {
                ReportProblemResult.NOT_FOUND
            }

            else -> {
                response.orThrow()
                ReportProblemResult.SENT
            }
        }
    }

    /** What the current user has reported. */
    suspend fun getOwn(cursor: String? = null): ProblemReportsResponse =
        core.http.get("/api/problems") { if (cursor != null) parameter("cursor", cursor) }.bodyOrThrow()

    /**
     * What all users have reported, only for those who manage the libraries.
     *
     * @param isClosed null for all.
     * @param type null for all.
     */
    suspend fun getAll(
        isClosed: Boolean? = null,
        type: ProblemType? = null,
        cursor: String? = null,
    ): ProblemReportsResponse =
        core.http
            .get("/api/problems/all") {
                if (isClosed != null) parameter("closed", isClosed)
                if (type != null) parameter("type", type.name)
                if (cursor != null) parameter("cursor", cursor)
            }.bodyOrThrow()

    suspend fun answer(
        id: Int,
        body: ProblemAnswerBody,
    ) {
        core.http
            .put("/api/problems/$id") {
                contentType(ContentType.Application.Json)
                setBody(body)
            }.orThrow()
        refreshOpenCount()
    }

    /** Keeps the numbers of open reports up to date until it is cancelled, only for those who manage the libraries. */
    suspend fun keepOpenCount() =
        core.sessionManager.userFlow
            .map { it?.id }
            .distinctUntilChanged()
            .collectLatest { userId ->
                forgetOthers(userId)
                while (userId != null) {
                    refreshOpenCount()
                    delay(COUNT_INTERVAL)
                }
            }

    private fun forgetOthers(userId: UserId?) {
        if (userId != countedFor) showCount(null)
        countedFor = userId
    }

    private suspend fun refreshOpenCount() {
        val userId = core.sessionManager.fetchUser()?.id
        val count = try {
            core.http
                .get("/api/problems/count")
                .bodyOrThrow<ProblemReportsCount>()
                .open
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (e is AnyStreamClientException && e.response == null) return
            // The server refuses it, or is an older one that answers with the web client.
            null
        }
        if (core.sessionManager.fetchUser()?.id == userId) showCount(count)
    }

    private fun showCount(count: Int?) {
        knownCount.value = count
        _openCount.value = count ?: 0
    }
}
