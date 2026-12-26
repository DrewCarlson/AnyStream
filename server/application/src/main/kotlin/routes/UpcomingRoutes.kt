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

import anystream.data.UserSession
import anystream.db.CalendarFeedDao
import anystream.db.UpcomingEpisodesDao
import anystream.db.UserAccessDao
import anystream.db.UserDao
import anystream.di.ServerScope
import anystream.models.Permission
import anystream.models.api.CalendarFeedResponse
import anystream.models.api.UpcomingEpisodesResponse
import anystream.service.calendar.toCalendar
import anystream.service.user.HouseholdService
import anystream.util.DEVICE_ONLY
import anystream.util.contentAccess
import anystream.util.findCurrentAccess
import anystream.util.secureRandom
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode.Companion.Forbidden
import io.ktor.http.HttpStatusCode.Companion.NoContent
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.withCharset
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import org.drewcarlson.ktor.permissions.withAnyPermission
import kotlin.time.Clock

private const val DEFAULT_DAYS = 60
private const val MAX_DAYS = 365
private const val TOKEN_BYTES = 24

/** When the next episodes of followed shows air, also as a calendar for other apps. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class UpcomingRoutes(
    private val upcomingEpisodesDao: UpcomingEpisodesDao,
    private val calendarFeedDao: CalendarFeedDao,
    private val userAccessDao: UserAccessDao,
    private val userDao: UserDao,
    private val householdService: HouseholdService,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/new-episodes") {
            authenticate {
                withAnyPermission(Permission.ViewCollection) {
                    get("/upcoming") { getUpcoming() }
                }
            }
            // The address gives access without a login.
            authenticate(DEVICE_ONLY) {
                withAnyPermission(Permission.ViewCollection) {
                    route("/calendar") {
                        get { getCalendarFeed() }
                        post { renewCalendar() }
                        delete {
                            calendarFeedDao.delete(userId())
                            call.respond(NoContent)
                        }
                    }
                }
            }
        }
        parent.get("/calendar/{token}.ics") { getCalendar() }
    }

    private suspend fun RoutingContext.getUpcoming() {
        val days = call.parameters["days"]?.toIntOrNull()?.coerceIn(1, MAX_DAYS) ?: DEFAULT_DAYS
        call.respond(UpcomingEpisodesResponse(upcomingEpisodesDao.find(userId(), contentAccess(userAccessDao), days)))
    }

    private suspend fun RoutingContext.isBorrowed() = householdService.isBorrowed(checkNotNull(call.principal<UserSession>()))

    private suspend fun RoutingContext.getCalendarFeed() {
        if (isBorrowed()) return call.respond(Forbidden)
        call.respond(CalendarFeedResponse(calendarFeedDao.findToken(userId())?.let(::calendarPath)))
    }

    private suspend fun RoutingContext.renewCalendar() {
        if (isBorrowed()) return call.respond(Forbidden)
        val token = secureRandom.nextBytes(TOKEN_BYTES).toHexString()
        calendarFeedDao.save(userId(), token)
        call.respond(CalendarFeedResponse(calendarPath(token)))
    }

    private suspend fun RoutingContext.getCalendar() {
        val userId = calendarFeedDao.findUser(call.parameters["token"]!!) ?: return call.respond(NotFound)
        val access = userAccessDao.findCurrentAccess(userId, userDao) ?: return call.respond(NotFound)
        val now = Clock.System.now()
        val calendar = upcomingEpisodesDao.find(userId, access, DEFAULT_DAYS, now).toCalendar(now)
        call.response.header(HttpHeaders.CacheControl, "private, no-cache")
        call.respondText(calendar, ContentType("text", "calendar").withCharset(Charsets.UTF_8))
    }

    private fun calendarPath(token: String) = "/api/calendar/$token.ics"

    private fun RoutingContext.userId() = checkNotNull(currentUserId())
}
