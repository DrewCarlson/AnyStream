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

import anystream.db.HistoryCursor
import anystream.db.PlaybackHistoryDao
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.models.Permission
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.OK
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import org.drewcarlson.ktor.permissions.withAnyPermission
import org.drewcarlson.ktor.permissions.withPermission
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

private const val PAGE_SIZE = 50
private const val DEFAULT_STATS_DAYS = 30
private val STATS_DAYS = 1..3650

/** What the current user played, and for administrators how much is played on the server. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class HistoryRoutes(
    private val historyDao: PlaybackHistoryDao,
    private val userAccessDao: UserAccessDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.authenticate {
            withAnyPermission(Permission.ViewCollection) {
                route("/history") {
                    get { getHistory() }
                    delete { deleteHistory() }
                    delete("/{entryId}") { deleteEntry() }
                }
            }
            withPermission(Permission.ConfigureSystem) {
                get("/admin/playback-stats") { getStats() }
            }
        }
    }

    suspend fun RoutingContext.getHistory() {
        val cursor = call.request.queryParameters["cursor"]
        val before = cursor?.let(HistoryCursor::parse)
        if (cursor != null && before == null) return call.respond(UnprocessableEntity)
        call.respond(historyDao.find(checkNotNull(currentUserId()), contentAccess(userAccessDao), PAGE_SIZE, before))
    }

    suspend fun RoutingContext.deleteHistory() {
        historyDao.deleteAll(checkNotNull(currentUserId()))
        call.respond(OK)
    }

    suspend fun RoutingContext.deleteEntry() {
        val id = call.parameters["entryId"]?.toIntOrNull()
        val isDeleted = id != null && historyDao.delete(checkNotNull(currentUserId()), id)
        call.respond(if (isDeleted) OK else NotFound)
    }

    suspend fun RoutingContext.getStats() {
        val days = call.request.queryParameters["days"]?.let { it.toIntOrNull() ?: 0 } ?: DEFAULT_STATS_DAYS
        if (days !in STATS_DAYS) return call.respond(UnprocessableEntity)
        call.respond(historyDao.fetchStats(since = Clock.System.now() - days.days))
    }
}
