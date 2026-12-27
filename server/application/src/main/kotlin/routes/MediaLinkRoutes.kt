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

import anystream.data.MetadataDbQueries
import anystream.data.UserSession
import anystream.db.MediaLinkDao
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.jobs.PreviewScheduler
import anystream.library.LibraryCoordinator
import anystream.library.LibraryReader
import anystream.media.scanner.MediaFileScanner
import anystream.models.DirectoryId
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.Permission
import anystream.models.RemoteId
import anystream.models.api.*
import anystream.models.filename
import anystream.util.authenticateChange
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.OK
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.drewcarlson.ktor.permissions.withAnyPermission

@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class MediaLinkRoutes(
    private val libraryReader: LibraryReader,
    private val coordinator: LibraryCoordinator,
    private val mediaLinkDao: MediaLinkDao,
    private val scanner: MediaFileScanner,
    private val queries: MetadataDbQueries,
    private val previewScheduler: PreviewScheduler,
    private val userAccessDao: UserAccessDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/medialink") {
            authenticate {
                withAnyPermission(Permission.ViewCollection) {
                    route("/{mediaLinkId}") {
                        get { getMediaLink() }
                    }
                }
                // Settings of the server have folders too.
                withAnyPermission(Permission.ManageCollection, Permission.ConfigureSystem) {
                    get("/libraries/list-files") { getListFiles() }
                }
                withAnyPermission(Permission.ManageCollection) {
                    get { getMediaLinks() }

                    route("/libraries") {
                        get { getLibraryFolders() }

                        post("/unmapped") { getUnmappedFiles() }
                    }

                    route("/{mediaLinkId}") {
                        post("/generate-preview") { generatePreview() }
                        // For older clients.
                        authenticateChange { get("/generate-preview") { generatePreview() } }

                        route("/matches") {
                            put { putMediaLinkMatch() }
                        }

                        delete { deleteMediaLink() }
                    }
                }
            }
        }
    }

    suspend fun RoutingContext.getMediaLinks() {
        val parent = call.parameters["parent"]
        val result = when {
            !parent.isNullOrBlank() -> mediaLinkDao.findByDirectoryId(DirectoryId(parent))
            else -> mediaLinkDao.all()
        }
            // TODO: Sort in query
            .sortedBy { it.filename }
        call.respond(result)
    }

    suspend fun RoutingContext.getLibraryFolders() {
        call.respond(LibraryFolderList(libraryReader.getLibraryFolders()))
    }

    suspend fun RoutingContext.getUnmappedFiles() {
        val import = runCatching { call.receive<MediaScanRequest?>() }
            .getOrNull() ?: return call.respond(UnprocessableEntity)
        call.respond(libraryReader.findUnmappedFiles(import))
    }

    suspend fun RoutingContext.getListFiles() {
        val root = call.parameters["root"]
        val showFiles = call.parameters["showFiles"]?.toBoolean() == true

        call.respond(libraryReader.listFiles(root, showFiles))
    }

    suspend fun RoutingContext.generatePreview() {
        val mediaLink = mediaLink() ?: return call.respond(NotFound)
        previewScheduler.request(mediaLink.id)
        call.respond(OK)
    }

    suspend fun RoutingContext.putMediaLinkMatch() {
        val mediaLink = mediaLink() ?: return call.respond(NotFound)
        val body = call.receive<JsonObject>()
        val remoteId = body["remoteId"]
            ?.jsonPrimitive
            ?.contentOrNull
            ?.let(RemoteId::parse)
            ?: return call.respond(UnprocessableEntity)
        call.respond(coordinator.rematch(mediaLink.id, remoteId, currentUserId()))
    }

    suspend fun RoutingContext.deleteMediaLink() {
        val mediaLink = mediaLink() ?: return call.respond(NotFound)
        scanner.remove(mediaLink)
        call.respond(OK)
    }

    suspend fun RoutingContext.getMediaLink() {
        val includeMetadata = call.parameters["includeMetadata"]?.toBoolean() == true
        val mediaLink = mediaLink() ?: return call.respond(NotFound)
        val session = checkNotNull(call.principal<UserSession>())
        val metadataId = mediaLink.metadataId
        val metadata = if (includeMetadata && metadataId != null) {
            queries.findMediaById(
                metadataId = metadataId,
                access = contentAccess(userAccessDao),
                includeLinks = false,
                includePlaybackStateForUser = session.userId,
                fileId = mediaLink.id,
            )
        } else {
            null
        }
        val bonus = if (includeMetadata && mediaLink.extraType != null) {
            queries.findBonusFile(mediaLink, contentAccess(userAccessDao))
        } else {
            null
        }
        val response = MediaLinkResponse(
            mediaLink = mediaLink,
            metadata = metadata ?: bonus?.second,
            bonusFile = bonus?.first,
        )
        call.respond(response)
    }

    private suspend fun RoutingContext.mediaLink(): MediaLink? {
        val mediaLinkId = call.parameters["mediaLinkId"]
            ?.takeIf(String::isNotBlank)
            ?.let(::MediaLinkId)
            ?: return run {
                call.respond(UnprocessableEntity)
                null
            }
        return mediaLinkDao.findById(mediaLinkId, contentAccess(userAccessDao))
    }
}
