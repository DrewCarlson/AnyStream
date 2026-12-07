/*
 * AnyStream
 * Copyright (C) 2022 AnyStream Maintainers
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
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.response.respondPath
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import org.drewcarlson.ktor.permissions.withAnyPermission
import java.nio.file.FileSystem
import kotlin.io.path.fileSize
import kotlin.io.path.isRegularFile

/** Apps keep all of it in memory, and nobody listens to more on a page. */
private const val MAX_THEME_SIZE = 20L * 1024 * 1024

/** The music for the pages of movies and shows. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class ThemeRoutes(
    private val libraryDao: LibraryDao,
    private val userAccessDao: UserAccessDao,
    private val fs: FileSystem,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/media/{metadataId}/theme") {
            authenticate {
                withAnyPermission(Permission.ViewCollection) {
                    get { getTheme() }
                }
            }
        }
    }

    private suspend fun RoutingContext.getTheme() {
        val titleId = MetadataId(call.parameters["metadataId"]!!)
        val file = libraryDao
            .findTheme(titleId, contentAccess(userAccessDao))
            ?.let(fs::getPath)
            ?.takeIf { it.isRegularFile() && it.fileSize() <= MAX_THEME_SIZE }
            ?: return call.respond(NotFound)
        call.respondPath(file)
    }
}
