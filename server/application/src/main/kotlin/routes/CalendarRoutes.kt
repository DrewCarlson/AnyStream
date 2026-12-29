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
import anystream.db.CalendarDao
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.models.Permission
import anystream.models.api.CALENDAR_DAYS_MAX
import anystream.models.api.CalendarKind
import anystream.models.api.CalendarScope
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import org.drewcarlson.ktor.permissions.withAnyPermission
import kotlin.time.Clock

private const val DEFAULT_DAYS = 31

/** When movies and episodes come out. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class CalendarRoutes(
    private val calendarDao: CalendarDao,
    private val userAccessDao: UserAccessDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.authenticate {
            withAnyPermission(Permission.ViewCollection) {
                get("/calendar") { getCalendar() }
            }
        }
    }

    private suspend fun RoutingContext.getCalendar() {
        val parameters = call.request.queryParameters
        val from = parameters["from"]?.let { parseDate(it) ?: return call.respond(UnprocessableEntity) }
            ?: Clock.System
                .now()
                .toLocalDateTime(TimeZone.UTC)
                .date
        val to = parameters["to"]?.let { parseDate(it) ?: return call.respond(UnprocessableEntity) }
            ?: from.plus(DEFAULT_DAYS - 1, DateTimeUnit.DAY)
        if (from.daysUntil(to) !in 0..<CALENDAR_DAYS_MAX) return call.respond(UnprocessableEntity)
        val session = checkNotNull(call.principal<UserSession>())
        call.respond(
            calendarDao.find(
                userId = session.userId,
                access = contentAccess(userAccessDao),
                from = from,
                to = to,
                scope = CalendarScope.entries.find { it.name.equals(parameters["scope"], ignoreCase = true) } ?: CalendarScope.ALL,
                kinds = parseKinds(parameters["kinds"]),
                canManage = Permission.check(Permission.ManageTorrents, session.permissions),
            ),
        )
    }

    /** Only with four digits for the year, as others aren't in the order of their text. */
    private fun parseDate(text: String): LocalDate? = runCatching { LocalDate.parse(text) }.getOrNull()?.takeIf { it.year in 1000..9998 }

    private fun parseKinds(text: String?): Set<CalendarKind> {
        val names = text?.split(',') ?: return CalendarKind.entries.toSet()
        return CalendarKind.entries.filter { kind -> names.any { it.equals(kind.name, ignoreCase = true) } }.toSet()
    }
}
