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
import anystream.models.MediaType
import anystream.models.Metadata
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
        call.respond(coordinator.refreshMetadata(target, request.depth, currentUserId()))
    }

    private suspend fun RoutingContext.refetchImages() {
        val target = parseTarget() ?: return
        call.respond(coordinator.refetchImages(target, currentUserId()))
    }

    private suspend fun RoutingContext.parseTarget(): MetadataTarget? {
        val rawId = call.parameters["metadataId"]
            ?.takeIf(String::isNotBlank)
            ?: run {
                call.respond(UnprocessableEntity)
                return null
            }
        // Accept either an opaque public ObjectId or a provider-scoped
        // RemoteId form (`wire:movie:N`). The row must exist; we read its
        // mediaType to pick the correct MetadataTarget variant so callers
        // don't have to repeat the type they already know server-side.
        val input = MetadataId(rawId)
        val record: Metadata? = if (input.isRemoteId) {
            metadataDao.findByRemoteId(input.value)
        } else {
            metadataDao.find(input)
        }
        if (record == null) {
            call.respond(UnprocessableEntity)
            return null
        }
        // A track is only known with its album.
        val target = record.mediaType.toRefreshTarget(record.id) ?: record.rootId?.let(MetadataTarget::Book)
        if (target == null) call.respond(UnprocessableEntity)
        return target
    }
}

/** Null for what only comes from the files. */
internal fun MediaType.toRefreshTarget(id: MetadataId): MetadataTarget? =
    when (this) {
        MediaType.MOVIE -> MetadataTarget.Movie(id)
        MediaType.TV_SHOW -> MetadataTarget.Show(id)
        MediaType.TV_SEASON -> MetadataTarget.Season(id)
        MediaType.TV_EPISODE -> MetadataTarget.Episode(id)
        MediaType.AUDIOBOOK, MediaType.BOOK, MediaType.MUSIC_ALBUM, MediaType.MUSIC_ARTIST -> MetadataTarget.Book(id)
        MediaType.MUSIC_TRACK -> null
    }
