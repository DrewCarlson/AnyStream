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
package anystream.routes

import anystream.acquisition.tracking.Requester
import anystream.data.UserSession
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.models.LibraryId
import anystream.models.Permission
import anystream.models.QualityProfileId
import anystream.models.RequestFilter
import anystream.models.RequestProblem
import anystream.models.api.ApproveRequestsBody
import anystream.models.api.CreateRequestBody
import anystream.models.api.DenyRequestsBody
import anystream.models.api.REQUEST_ANSWER_LENGTH_MAX
import anystream.models.api.RequestError
import anystream.models.api.RequestTargetBody
import anystream.models.api.RequestsCount
import anystream.models.api.SeenRequestsBody
import anystream.models.api.StopRequestsBody
import anystream.service.requests.MediaRequests
import anystream.service.requests.RequestReviews
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.Accepted
import io.ktor.http.HttpStatusCode.Companion.Created
import io.ktor.http.HttpStatusCode.Companion.NoContent
import io.ktor.http.HttpStatusCode.Companion.OK
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import org.drewcarlson.ktor.permissions.withAnyPermission
import org.drewcarlson.ktor.permissions.withPermission

/** What users would like to have, and what those who manage downloads decide about it. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class RequestRoutes(
    private val requests: MediaRequests,
    private val reviews: RequestReviews,
    private val userAccessDao: UserAccessDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.authenticate {
            withAnyPermission(Permission.ViewCollection) {
                route("/requests") {
                    get { getOwn() }
                    post { create() }
                    put("/seen") {
                        val body = receiveAcquisitionBody<SeenRequestsBody>() ?: return@put
                        requests.markSeen(body, userId())
                        call.respond(NoContent)
                    }
                    route("/{id}") {
                        get { answerAcquisition { requests.findOwn(id(), requester()) ?: throw notFound() } }
                        delete {
                            answerAcquisition {
                                requests.withdraw(id(), userId())
                                NoContent
                            }
                        }
                    }
                }
            }
            withPermission(Permission.ManageTorrents) {
                route("/requests") {
                    get("/all") { getAll() }
                    get("/count") { call.respond(RequestsCount(reviews.countToReview(requester()))) }
                    get("/{id}/review") { review() }
                    post("/approve") {
                        val body = receiveAcquisitionBody<ApproveRequestsBody>() ?: return@post
                        answerAcquisition(Accepted) { requests.approve(body, requester()) }
                    }
                    post("/target") {
                        val body = receiveAcquisitionBody<RequestTargetBody>() ?: return@post
                        answerAcquisition { requests.findTarget(body, requester()) }
                    }
                    post("/deny") {
                        val body = receiveAcquisitionBody<DenyRequestsBody>() ?: return@post
                        val isTooLong = (body.reason?.trim()?.length ?: 0) > REQUEST_ANSWER_LENGTH_MAX
                        if (isTooLong) return@post call.respond(UnprocessableEntity)
                        answerAcquisition { requests.deny(body, requester()) }
                    }
                    post("/stop") {
                        val body = receiveAcquisitionBody<StopRequestsBody>() ?: return@post
                        answerAcquisition { requests.stop(body, requester()) }
                    }
                }
            }
        }
    }

    private fun notFound() = RequestException(RequestProblem.REQUEST_NOT_FOUND)

    private fun RoutingContext.id(): Int = call.parameters["id"]?.toIntOrNull() ?: throw notFound()

    private fun RoutingContext.userId() = checkNotNull(currentUserId())

    private suspend fun RoutingContext.requester() = Requester(userId(), contentAccess(userAccessDao))

    /** Null for the first page. */
    private fun RoutingContext.findCursor(): Result<Int?> = runCatching { call.request.queryParameters["cursor"]?.toInt() }

    private suspend fun RoutingContext.getOwn() {
        val cursor = findCursor().getOrElse { return call.respond(UnprocessableEntity) }
        val isUnseen = call.request.queryParameters["unseen"] == "true"
        call.respond(requests.findOwn(requester(), cursor, isUnseen))
    }

    private suspend fun RoutingContext.create() {
        val body = receiveAcquisitionBody<CreateRequestBody>() ?: return
        val session = checkNotNull(call.principal<UserSession>())
        val canApprove = Permission.check(Permission.ManageTorrents, session.permissions)
        val created = try {
            requests.create(body, requester(), canApprove)
        } catch (e: RequestException) {
            return call.respond(e.problem.status, RequestError(e.problem))
        }
        call.respond(if (created.isNew) Created else OK, created.request)
    }

    private suspend fun RoutingContext.getAll() {
        val cursor = findCursor().getOrElse { return call.respond(UnprocessableEntity) }
        val filter = when (val name = call.request.queryParameters["state"]) {
            null -> RequestFilter.OPEN
            else -> RequestFilter.entries.find { it.name == name } ?: return call.respond(UnprocessableEntity)
        }
        call.respond(reviews.findAll(filter, requester(), cursor))
    }

    private suspend fun RoutingContext.review() {
        val query = call.request.queryParameters
        answerAcquisition {
            reviews.review(
                id = id(),
                approver = requester(),
                libraryId = query["libraryId"]?.let(::LibraryId),
                qualityProfileId = query["qualityProfileId"]?.let(::QualityProfileId),
            )
        }
    }
}
