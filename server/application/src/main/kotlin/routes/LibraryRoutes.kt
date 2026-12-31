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
import anystream.db.LibraryFilterCache
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.library.LibraryCoordinator
import anystream.library.LibraryMaintenance
import anystream.library.LibraryReader
import anystream.models.DirectoryId
import anystream.models.LibraryFilters
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.Permission
import anystream.models.TagId
import anystream.models.VideoResolution
import anystream.models.api.AddLibraryFolderRequest
import anystream.models.api.AddLibraryFolderResponse
import anystream.util.authenticateChange
import anystream.util.contentAccess
import anystream.util.logger
import anystream.util.respondTagged
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.http.Parameters
import io.ktor.server.auth.authenticate
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.drewcarlson.ktor.permissions.withAnyPermission
import org.drewcarlson.ktor.permissions.withPermission
import java.io.File

@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class LibraryRoutes(
    private val libraryReader: LibraryReader,
    private val coordinator: LibraryCoordinator,
    private val queries: MetadataDbQueries,
    private val maintenance: LibraryMaintenance,
    private val userAccessDao: UserAccessDao,
    private val filterCache: LibraryFilterCache,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/library") {
            authenticate {
                withAnyPermission(Permission.ViewCollection) {
                    get { getLibraries() }

                    route("/{libraryId}") {
                        get { getLibrary() }
                        get("/filters") { getFilters() }
                        get("/letters") { getLetters() }

                        withPermission(Permission.ManageCollection) {
                            route("/directories") {
                                get { getDirectories() }
                            }
                        }
                    }
                }
                withAnyPermission(Permission.ManageCollection) {
                    route("/directory/{directoryId}") {
                        authenticateChange { get("/scan") { getScanLibraryDirectory() } }
                        delete { deleteLibraryDirectory() }
                    }

                    route("/{libraryId}") {
                        put { addLibraryFolder() }

                        authenticateChange { get("/scan") { getScanLibrary() } }

                        route("/missing") {
                            get { getMissingFiles() }
                            delete { deleteMissingFiles() }
                        }
                    }
                }
            }
        }
    }

    suspend fun RoutingContext.getLibraries() {
        val access = contentAccess(userAccessDao)
        respondTagged(libraryReader.getLibraries().filter { access.allowsLibrary(it.id) })
    }

    suspend fun RoutingContext.getLibrary() {
        val libraryId = LibraryId(call.parameters["libraryId"] ?: return call.respond(NotFound))
        val includeLinks = call.parameters["includeLinks"]?.toBoolean() ?: false
        val access = contentAccess(userAccessDao)
        val library = libraryReader.getLibrary(libraryId)?.takeIf { access.allowsLibrary(it.id) }
            ?: return call.respond(NotFound)

        val offset = call.parameters["offset"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val limit = call.parameters["limit"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val query = call.parameters.toLibraryQuery()
        val userId = currentUserId()

        when (library.mediaKind) {
            MediaKind.MOVIE -> {
                call.respond(queries.findMovies(access, includeLinks, limit, offset, libraryId, query, userId))
            }

            MediaKind.TV -> {
                call.respond(queries.findShows(access, includeLinks, limit, offset, libraryId, query, userId))
            }

            // Music and audiobooks have their own routes.
            else -> {
                call.respond(NotFound)
            }
        }
    }

    suspend fun RoutingContext.getFilters() {
        val libraryId = LibraryId(call.parameters["libraryId"] ?: return call.respond(NotFound))
        val access = contentAccess(userAccessDao)
        val library = libraryReader.getLibrary(libraryId)?.takeIf { access.allowsLibrary(it.id) }
            ?: return call.respond(NotFound)
        val type = library.mediaKind.titleType
        respondTagged(if (type == null) LibraryFilters() else filterCache.find(type, libraryId, access))
    }

    /** Where each letter starts among the titles that the same parameters list. */
    suspend fun RoutingContext.getLetters() {
        val libraryId = LibraryId(call.parameters["libraryId"] ?: return call.respond(NotFound))
        val access = contentAccess(userAccessDao)
        val library = libraryReader.getLibrary(libraryId)?.takeIf { access.allowsLibrary(it.id) }
            ?: return call.respond(NotFound)
        val type = library.mediaKind.titleType ?: return call.respond(NotFound)
        respondTagged(queries.metadataDao.findLetters(type, libraryId, access, call.parameters.toLibraryQuery(), currentUserId()))
    }

    suspend fun RoutingContext.getDirectories() {
        val libraryId =
            call.parameters["libraryId"]
                ?.let(::LibraryId)
                ?: return call.respond(NotFound)
        call.respond(libraryReader.getLibraryRootDirectories(libraryId))
    }

    suspend fun RoutingContext.getMissingFiles() {
        val libraryId = LibraryId(call.parameters["libraryId"] ?: return call.respond(NotFound))
        if (libraryReader.getLibrary(libraryId) == null) return call.respond(NotFound)
        call.respond(maintenance.findMissingFiles(libraryId))
    }

    suspend fun RoutingContext.deleteMissingFiles() {
        val libraryId = LibraryId(call.parameters["libraryId"] ?: return call.respond(NotFound))
        if (libraryReader.getLibrary(libraryId) == null) return call.respond(NotFound)
        call.respond(maintenance.removeMissingFiles(libraryId))
    }

    suspend fun RoutingContext.getScanLibraryDirectory() {
        val directoryId =
            call.parameters["directoryId"]
                ?.let(::DirectoryId)
                ?: return call.respond(UnprocessableEntity)

        if (libraryReader.getDirectory(directoryId) == null) {
            return call.respond(NotFound)
        }

        call.respond(coordinator.rescanDirectory(directoryId, currentUserId()))
    }

    suspend fun RoutingContext.deleteLibraryDirectory() {
        val directoryId =
            call.parameters["directoryId"]
                ?.let(::DirectoryId)
                ?: return call.respond(UnprocessableEntity)

        if (libraryReader.getDirectory(directoryId) == null) {
            return call.respond(NotFound)
        }

        call.respond(coordinator.removeLibraryRoot(directoryId, currentUserId()))
    }

    suspend fun RoutingContext.addLibraryFolder() {
        val libraryId =
            call.parameters["libraryId"]
                ?.let(::LibraryId)
                ?: return call.respond(UnprocessableEntity)

        val request = try {
            call.receive<AddLibraryFolderRequest>()
        } catch (e: ContentTransformationException) {
            logger.error("Failed to parse request body", e)
            return call.respond(AddLibraryFolderResponse.RequestError("The request can't be read."))
        }

        if (!isFolder(request.path)) return call.respond(UnprocessableEntity, "This folder doesn't exist on the server.")

        call.respond(coordinator.addLibraryRoot(libraryId, request.path, currentUserId()))
    }

    suspend fun RoutingContext.getScanLibrary() {
        val libraryId =
            call.parameters["libraryId"]
                ?.let(::LibraryId)
                ?: return call.respond(UnprocessableEntity)
        call.respond(coordinator.rescanLibrary(libraryId, currentUserId()))
    }
}

private suspend fun isFolder(path: String): Boolean = withContext(Dispatchers.IO) { path.isNotBlank() && File(path).isDirectory }

/** What a library lists, null for kinds without sorting and filters. */
private val MediaKind.titleType: MediaType?
    get() = when (this) {
        MediaKind.MOVIE -> MediaType.MOVIE
        MediaKind.TV -> MediaType.TV_SHOW
        MediaKind.MUSIC -> MediaType.MUSIC_ALBUM
        MediaKind.BOOK -> MediaType.BOOK
        else -> null
    }

/** Values that can't be read are ignored. */
internal fun Parameters.toLibraryQuery(): LibraryQuery {
    fun text(name: String) = get(name)?.ifBlank { null }
    return LibraryQuery(
        sort = LibrarySort.entries.firstOrNull { it.name.equals(text("sort"), ignoreCase = true) } ?: LibrarySort.TITLE,
        descending = text("descending")?.toBooleanStrictOrNull(),
        genre = text("genre")?.let(::TagId),
        decade = text("decade")?.toIntOrNull(),
        contentRating = text("contentRating"),
        watched = text("watched")?.toBooleanStrictOrNull(),
        minRating = text("minRating")?.toIntOrNull(),
        resolution = VideoResolution.entries.firstOrNull { it.name.equals(text("resolution"), ignoreCase = true) },
        addedWithin = text("addedWithin")?.toIntOrNull(),
        isStarted = text("isStarted")?.toBooleanStrictOrNull(),
        isHdr = text("isHdr")?.toBooleanStrictOrNull(),
        audioLanguage = text("audioLanguage"),
    )
}
