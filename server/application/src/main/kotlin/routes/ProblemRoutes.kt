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
package anystream.routes

import anystream.db.ProblemReportDao
import anystream.db.ProblemReportResult
import anystream.db.ReportedPlayback
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.models.Permission
import anystream.models.ProblemType
import anystream.models.api.MAX_PROBLEM_TEXT_LENGTH
import anystream.models.api.ProblemAnswerBody
import anystream.models.api.ProblemReportBody
import anystream.models.api.ProblemReportsCount
import anystream.service.stream.StreamService
import anystream.util.clientDevice
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.Created
import io.ktor.http.HttpStatusCode.Companion.NoContent
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.TooManyRequests
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import org.drewcarlson.ktor.permissions.withAnyPermission
import org.drewcarlson.ktor.permissions.withPermission
import kotlin.time.Duration

private const val PAGE_SIZE = 50

/** Problems that viewers report, and those who manage the libraries solve. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class ProblemRoutes(
    private val reportDao: ProblemReportDao,
    private val streamService: StreamService,
    private val userAccessDao: UserAccessDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.authenticate {
            withAnyPermission(Permission.ViewCollection) {
                route("/problems") {
                    get { getOwnReports() }
                    post { createReport() }
                }
            }
            withPermission(Permission.ManageCollection) {
                route("/problems") {
                    get("/all") { getAllReports() }
                    get("/count") { call.respond(ProblemReportsCount(reportDao.countOpen())) }
                    put("/{reportId}") { answerReport() }
                }
            }
        }
    }

    private suspend fun RoutingContext.createReport() {
        val body = runCatching { call.receive<ProblemReportBody>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        val text = body.text.trim()
        val isEmpty = text.isEmpty() && (body.type == null || body.type == ProblemType.OTHER)
        if (isEmpty || text.length > MAX_PROBLEM_TEXT_LENGTH) return call.respond(UnprocessableEntity)
        val userId = checkNotNull(currentUserId())
        val player = body.mediaLinkId?.let { streamService.findSession(it, userId) }
        val device = call.clientDevice()
        val playback = ReportedPlayback(
            position = body.position?.takeIf { it.isFinite() && it >= Duration.ZERO } ?: player?.state?.position,
            method = player?.method,
            reasons = player?.reasons.orEmpty(),
            device = device?.name,
            client = device?.client,
        )
        val status = when (reportDao.create(userId, body.copy(text = text), playback, contentAccess(userAccessDao))) {
            ProblemReportResult.CREATED -> Created
            ProblemReportResult.UNKNOWN_TITLE -> NotFound
            ProblemReportResult.TOO_MANY -> TooManyRequests
        }
        call.respond(status)
    }

    private suspend fun RoutingContext.getOwnReports() {
        val before = findCursor().getOrElse { return call.respond(UnprocessableEntity) }
        call.respond(reportDao.find(checkNotNull(currentUserId()), contentAccess(userAccessDao), PAGE_SIZE, before))
    }

    private suspend fun RoutingContext.getAllReports() {
        val before = findCursor().getOrElse { return call.respond(UnprocessableEntity) }
        val isClosed = call.request.queryParameters["closed"]?.toBooleanStrictOrNull()
        val type = call.request.queryParameters["type"]?.let { name ->
            ProblemType.entries.firstOrNull { it.name == name } ?: return call.respond(UnprocessableEntity)
        }
        call.respond(reportDao.findAll(PAGE_SIZE, before, isClosed, type))
    }

    private suspend fun RoutingContext.answerReport() {
        val body = runCatching { call.receive<ProblemAnswerBody>() }.getOrNull()
        val answer = body?.answer?.trim()
        if (body == null || (answer != null && answer.length > MAX_PROBLEM_TEXT_LENGTH)) return call.respond(UnprocessableEntity)
        val id = call.parameters["reportId"]?.toIntOrNull()
        val isKnown = id != null && reportDao.answer(id, answer, body.isClosed)
        call.respond(if (isKnown) NoContent else NotFound)
    }

    /** Null for the first page. */
    private fun RoutingContext.findCursor(): Result<Int?> = runCatching { call.request.queryParameters["cursor"]?.toInt() }
}
