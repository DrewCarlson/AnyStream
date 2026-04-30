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

import anystream.db.MetadataDao
import anystream.di.ServerScope
import anystream.library.LibraryCoordinator
import anystream.models.MetadataId
import anystream.models.MetadataTarget
import anystream.models.Permission
import anystream.models.api.RefreshMetadataRequest
import anystream.util.isRemoteId
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import org.drewcarlson.ktor.permissions.withPermission

@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class MetadataRefreshRoutes(
    private val coordinator: LibraryCoordinator,
    private val metadataDao: MetadataDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/metadata/{metadataId}") {
            authenticate {
                withPermission(Permission.ManageCollection) {
                    post("/refresh") { refresh() }
                    post("/refetch-images") { refetchImages() }
                }
            }
        }
    }

    private suspend fun RoutingContext.refresh() {
        val target = parseTarget() ?: return
        val request = call.receive<RefreshMetadataRequest>()
        call.respond(coordinator.refreshMetadata(target, request.depth))
    }

    private suspend fun RoutingContext.refetchImages() {
        val target = parseTarget() ?: return
        call.respond(coordinator.refetchImages(target))
    }

    private suspend fun RoutingContext.parseTarget(): MetadataTarget? {
        val rawId = call.parameters["metadataId"]
            ?.takeIf(String::isNotBlank)
            ?: run {
                call.respond(UnprocessableEntity)
                return null
            }
        val mediaType = call.parameters["mediaType"]?.lowercase()
        // Accept either an opaque public ObjectId or a provider-scoped
        // RemoteId form (`wire:movie:N`). RemoteId form is looked up via
        // `metadata.remote_id`; if the row exists, its opaque id wins.
        // RemoteId form for a not-yet-imported target passes through so the
        // refresher can create the row in its first run.
        val input = MetadataId(rawId)
        val id = if (input.isRemoteId) {
            metadataDao.findByRemoteId(input.value)?.id ?: input
        } else {
            input
        }
        return when (mediaType) {
            "movie" -> {
                MetadataTarget.Movie(id)
            }

            "show" -> {
                MetadataTarget.Show(id)
            }

            "season" -> {
                MetadataTarget.Season(id)
            }

            "episode" -> {
                MetadataTarget.Episode(id)
            }

            else -> {
                call.respond(UnprocessableEntity)
                null
            }
        }
    }
}
