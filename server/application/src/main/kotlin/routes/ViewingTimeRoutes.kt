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

import anystream.data.UserSession
import anystream.di.ServerScope
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.api.EXTRA_VIEWING_MINUTES
import anystream.models.api.ExtraViewingTimeBody
import anystream.models.api.ViewingLimits
import anystream.service.stream.viewing.ViewingTimes
import anystream.service.user.HouseholdService
import anystream.util.DEVICE_ONLY
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.datetime.TimeZoneContext
import org.drewcarlson.ktor.permissions.withAnyPermission
import kotlin.time.Duration.Companion.minutes

/** How long and when managed profiles may watch, only for the user who manages them. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class ViewingTimeRoutes(
    private val householdService: HouseholdService,
    private val viewingTimes: ViewingTimes,
) : RoutingController {
    override fun init(parent: Route) {
        parent.authenticate(DEVICE_ONLY) {
            withAnyPermission(Permission.ViewCollection) {
                route("/household/profiles/{userId}/viewing-time") {
                    get { findProfile()?.let { respondViewingTime(it) } }
                    put { saveLimits() }
                    post("/extra") { extend() }
                }
            }
        }
    }

    /** Answers the request when the user doesn't manage the profile. */
    private suspend fun RoutingContext.findProfile(): UserId? {
        val session = checkNotNull(call.principal<UserSession>())
        val profile = householdService.findManaged(session, UserId(call.parameters["userId"]!!))?.takeIf { it.householdId != null }
        if (profile == null) call.respond(NotFound)
        return profile?.id
    }

    private suspend fun RoutingContext.respondViewingTime(userId: UserId) =
        call.respond(viewingTimes.find(userId)?.toViewingTime() ?: NotFound)

    private suspend fun RoutingContext.saveLimits() {
        val userId = findProfile() ?: return
        val limits = runCatching { call.receive<ViewingLimits>() }.getOrNull()
        val isKnownZone = limits?.timeZone?.let { TimeZoneContext.System.getOrNull(it) != null } ?: true
        if (limits?.isValid != true || !isKnownZone) return call.respond(UnprocessableEntity)
        viewingTimes.saveLimits(userId, limits)
        respondViewingTime(userId)
    }

    private suspend fun RoutingContext.extend() {
        val userId = findProfile() ?: return
        val body = runCatching { call.receive<ExtraViewingTimeBody>() }.getOrNull()
        if (body == null || body.minutes !in EXTRA_VIEWING_MINUTES) return call.respond(UnprocessableEntity)
        call.respond(viewingTimes.extend(userId, body.minutes.minutes)?.toViewingTime() ?: NotFound)
    }
}
