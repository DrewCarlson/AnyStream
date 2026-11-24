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

import anystream.commands.WorkerOutcome
import anystream.data.*
import anystream.db.MetadataDao
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.metadata.core.CoreMetadataService
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.RemoteId
import anystream.models.api.*
import anystream.service.stream.WatchedStateService
import anystream.util.contentAccess
import anystream.util.isRemoteId
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.NoContent
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.server.auth.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import org.drewcarlson.ktor.permissions.withAnyPermission

@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class MediaRoutes(
    private val core: CoreMetadataService,
    private val queries: MetadataDbQueries,
    private val metadataDao: MetadataDao,
    private val watchedStateService: WatchedStateService,
    private val userAccessDao: UserAccessDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/media") {
            authenticate {
                withAnyPermission(Permission.ViewCollection) {
                    route("/{metadataId}") {
                        get { getMedia() }
                        put("/watched") { setWatched(isWatched = true) }
                        delete("/watched") { setWatched(isWatched = false) }
                        delete("/progress") { removeFromWatching() }
                    }
                }

                withAnyPermission(Permission.ManageCollection) {
                    route("/{metadataId}") {
                    }
                }
            }
        }
    }

    suspend fun RoutingContext.getMedia() {
        val session = checkNotNull(call.principal<UserSession>())
        val metadataId = call.parameters["metadataId"]
            ?.let(::MetadataId)
            ?: return call.respond(NotFound)
        val includeLinks = call.parameters["includeLinks"]?.toBoolean() ?: true
        val includePlaybackState =
            call.parameters["includePlaybackStates"]?.toBoolean() ?: true
        val playbackStateUserId = if (includePlaybackState) session.userId else null

        val effectiveId = if (metadataId.isRemoteId) {
            val remoteId = RemoteId.parse(metadataId.value)
                ?: return call.respond(NotFound)
            when (core.import(remoteId)) {
                is WorkerOutcome.Success -> {
                    metadataDao.findByRemoteId(remoteId.canonical)?.id
                        ?: return call.respond(NotFound)
                }

                is WorkerOutcome.Failure -> {
                    return call.respond(NotFound)
                }
            }
        } else {
            metadataId
        }

        val response = queries.findMediaById(
            metadataId = effectiveId,
            access = contentAccess(userAccessDao),
            includeLinks = includeLinks,
            includePlaybackStateForUser = playbackStateUserId,
        )
        if (response == null) {
            call.respond(NotFound)
        } else {
            call.respond(response)
        }
    }

    suspend fun RoutingContext.setWatched(isWatched: Boolean) {
        val metadataId = MetadataId(call.parameters["metadataId"]!!)
        val isKnown = watchedStateService.setWatched(checkNotNull(currentUserId()), metadataId, contentAccess(userAccessDao), isWatched)
        call.respond(if (isKnown) NoContent else NotFound)
    }

    suspend fun RoutingContext.removeFromWatching() {
        val metadataId = MetadataId(call.parameters["metadataId"]!!)
        val isKnown = watchedStateService.removeFromWatching(checkNotNull(currentUserId()), metadataId, contentAccess(userAccessDao))
        call.respond(if (isKnown) NoContent else NotFound)
    }
}
