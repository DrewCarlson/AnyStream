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

import anystream.db.LibraryDao
import anystream.di.ServerScope
import anystream.library.LibraryCoordinator
import anystream.metadata.nfo.NfoMetadata
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.Permission
import anystream.models.api.LibraryNfoOptions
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
import io.ktor.server.routing.*
import org.drewcarlson.ktor.permissions.withPermission

/** Whether NFO files are written for the titles of a library. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class NfoRoutes(
    private val libraryDao: LibraryDao,
    private val nfoMetadata: NfoMetadata,
    private val coordinator: LibraryCoordinator,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/library/{libraryId}/nfo") {
            authenticate {
                withPermission(Permission.ManageCollection) {
                    get { findLibrary()?.let { call.respond(LibraryNfoOptions(nfoMetadata.isWritten(it.id))) } }
                    put { setOptions() }
                }
            }
        }
    }

    private suspend fun RoutingContext.setOptions() {
        val library = findLibrary() ?: return
        val options = runCatching { call.receive<LibraryNfoOptions>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        val wasWritten = nfoMetadata.isWritten(library.id)
        nfoMetadata.setWritten(library.id, options.writesFiles)
        // A scan writes the files of the titles that are there already.
        if (options.writesFiles && !wasWritten) coordinator.rescanLibrary(library.id, currentUserId())
        call.respond(NoContent)
    }

    /** Null when it was answered that there is no such library. */
    private suspend fun RoutingContext.findLibrary(): Library? {
        val library = libraryDao.fetchLibrary(LibraryId(call.parameters["libraryId"]!!))
        if (library == null) call.respond(NotFound)
        return library
    }
}
