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

import anystream.data.PreparedFileQueries
import anystream.db.PreparedVersionDao
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.jobs.PreparedVersionScheduler
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.PreparedVersionState
import anystream.models.api.PrepareVersionsBody
import anystream.models.api.PrepareVersionsResponse
import anystream.models.api.PreparedVersionsResponse
import anystream.service.stream.encoding.PREPARED_QUALITIES
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.NoContent
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import org.drewcarlson.ktor.permissions.withAnyPermission

private const val MAX_PAGE_SIZE = 200

/** Versions that are converted in advance, for those who manage the library. They see everything in it. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class PreparedVersionRoutes(
    private val dao: PreparedVersionDao,
    private val queries: PreparedFileQueries,
    private val scheduler: PreparedVersionScheduler,
    private val userAccessDao: UserAccessDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/prepared-versions") {
            authenticate {
                withAnyPermission(Permission.ManageCollection) {
                    get { getVersions() }
                    post { orderVersions() }
                    delete { deleteVersions() }
                    delete("/{id}") { respondDone(scheduler.delete(versionId())) }
                    post("/{id}/retry") { respondDone(scheduler.retry(versionId())) }
                }
            }
        }
    }

    private suspend fun RoutingContext.getVersions() {
        val titleId = call.parameters["metadataId"]?.let(::MetadataId)
        val state = call.parameters["state"]?.let { findState(it) ?: return call.respond(UnprocessableEntity) }
        val offset = call.parameters["offset"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val limit = call.parameters["limit"]?.toIntOrNull()?.coerceIn(1, MAX_PAGE_SIZE) ?: MAX_PAGE_SIZE
        val response = PreparedVersionsResponse(
            versions = dao.find(titleId, state, offset, limit),
            total = dao.countAll(titleId, state),
            counts = dao.countByState().mapKeys { (state) -> state.name },
            current = scheduler.progress,
            waitingFor = scheduler.waitingFor,
            usedBytes = dao.fetchUsedBytes(),
            maxBytes = scheduler.fetchMaxBytes(),
            qualities = PREPARED_QUALITIES,
        )
        call.respond(response)
    }

    private suspend fun RoutingContext.orderVersions() {
        val body = runCatching { call.receive<PrepareVersionsBody>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        val titleId = body.metadataId
        val libraryId = body.libraryId
        if (body.quality !in PREPARED_QUALITIES) return call.respond(UnprocessableEntity)
        val userId = checkNotNull(currentUserId())
        val access = contentAccess(userAccessDao)
        val files = when {
            titleId != null -> queries.findOfTitle(titleId, access, userId)
            libraryId != null -> queries.findUnwatched(libraryId, access, userId)
            else -> return call.respond(UnprocessableEntity)
        } ?: return call.respond(NotFound)
        call.respond(PrepareVersionsResponse(added = scheduler.order(files, body.quality)))
    }

    private suspend fun RoutingContext.deleteVersions() {
        // It would delete those of all other titles as well.
        if (call.parameters["metadataId"] != null) return call.respond(UnprocessableEntity)
        val state = call.parameters["state"]?.let(::findState) ?: return call.respond(UnprocessableEntity)
        scheduler.deleteAll(state)
        call.respond(NoContent)
    }

    private fun findState(name: String): PreparedVersionState? = PreparedVersionState.entries.find { it.name == name }

    /** No version has the id 0. */
    private fun RoutingContext.versionId(): Int = call.parameters["id"]?.toIntOrNull() ?: 0

    private suspend fun RoutingContext.respondDone(isKnown: Boolean) = call.respond(if (isKnown) NoContent else NotFound)
}
