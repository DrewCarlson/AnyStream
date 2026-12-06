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

import anystream.models.ProblemType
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
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.time.Duration.Companion.minutes

private val COUNT_INTERVAL = 5.minutes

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
    private val _openCount = MutableStateFlow(0)

    /** Up to date during [keepOpenCount]. */
    val openCount: StateFlow<Int> = _openCount.asStateFlow()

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

    /** Keeps [openCount] up to date until it is cancelled, only for those who manage the libraries. */
    suspend fun keepOpenCount() {
        while (true) {
            refreshOpenCount()
            delay(COUNT_INTERVAL)
        }
    }

    private suspend fun refreshOpenCount() {
        _openCount.value = try {
            core.http
                .get("/api/problems/count")
                .bodyOrThrow<ProblemReportsCount>()
                .open
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Browsers report a lost connection as an error, and older servers answer with the web client.
            return
        }
    }
}
