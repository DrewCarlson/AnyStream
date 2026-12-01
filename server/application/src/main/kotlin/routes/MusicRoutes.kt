/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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

import anystream.db.MusicDao
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.models.LibraryId
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.server.auth.authenticate
import io.ktor.server.response.*
import io.ktor.server.routing.*
import org.drewcarlson.ktor.permissions.withAnyPermission

@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class MusicRoutes(
    private val musicDao: MusicDao,
    private val userAccessDao: UserAccessDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/music") {
            authenticate {
                withAnyPermission(Permission.ViewCollection) {
                    get("/albums/{albumId}") { getAlbum() }
                    get("/artists/{artistId}") { getArtist() }
                    route("/library/{libraryId}") {
                        get("/albums") { getAlbums() }
                        get("/artists") { getArtists() }
                    }
                }
            }
        }
    }

    suspend fun RoutingContext.getAlbums() {
        val libraryId = LibraryId(call.parameters["libraryId"]!!)
        val access = contentAccess(userAccessDao)
        if (!access.allowsLibrary(libraryId)) return call.respond(NotFound)
        call.respond(musicDao.findAlbums(libraryId, access, call.parameters.toLibraryQuery(), number("limit"), number("offset")))
    }

    suspend fun RoutingContext.getArtists() {
        val libraryId = LibraryId(call.parameters["libraryId"]!!)
        val access = contentAccess(userAccessDao)
        if (!access.allowsLibrary(libraryId)) return call.respond(NotFound)
        val descending = call.parameters["descending"]?.toBooleanStrictOrNull() == true
        call.respond(musicDao.findArtists(libraryId, access, descending, number("limit"), number("offset")))
    }

    suspend fun RoutingContext.getAlbum() {
        val albumId = MetadataId(call.parameters["albumId"]!!)
        call.respond(musicDao.findAlbum(albumId, contentAccess(userAccessDao)) ?: NotFound)
    }

    suspend fun RoutingContext.getArtist() {
        val artistId = MetadataId(call.parameters["artistId"]!!)
        call.respond(musicDao.findArtist(artistId, contentAccess(userAccessDao)) ?: NotFound)
    }

    private fun RoutingContext.number(name: String): Int = call.parameters[name]?.toIntOrNull()?.coerceAtLeast(0) ?: 0
}
