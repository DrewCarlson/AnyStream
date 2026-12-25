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
import anystream.data.UserMediaStateQueries
import anystream.db.UserAccessDao
import anystream.db.WatchlistDao
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.api.WatchlistResponse
import anystream.util.contentAccess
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
class WatchlistRoutes(
    private val queries: MetadataDbQueries,
    private val userMediaStateQueries: UserMediaStateQueries,
    private val watchlistDao: WatchlistDao,
    private val userAccessDao: UserAccessDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/watchlist") {
            authenticate {
                withAnyPermission(Permission.ViewCollection) {
                    get { getWatchlist() }
                    route("/{metadataId}") {
                        put { change(watchlistDao::add) }
                        delete { change(watchlistDao::remove) }
                    }
                }
            }
        }
    }

    private suspend fun RoutingContext.getWatchlist() {
        val userId = checkNotNull(currentUserId())
        val access = contentAccess(userAccessDao)
        val items = queries.findWatchlist(userId, access)
        val userStates = userMediaStateQueries.findStates(
            userId = userId,
            access = access,
            titles = items.mapNotNull { it.movie?.id },
            shows = items.mapNotNull { it.tvShow?.id },
        )
        call.respond(WatchlistResponse(items, userStates))
    }

    private suspend fun RoutingContext.change(change: suspend (UserId, MetadataId, ContentAccess) -> Boolean) {
        val metadataId = MetadataId(call.parameters["metadataId"]!!)
        val isKnown = change(checkNotNull(currentUserId()), metadataId, contentAccess(userAccessDao))
        call.respond(if (isKnown) NoContent else NotFound)
    }
}
