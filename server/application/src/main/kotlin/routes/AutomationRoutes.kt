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

import anystream.acquisition.automation.AutomationState
import anystream.acquisition.tracking.Requester
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.models.Permission
import anystream.models.api.PauseAutomationBody
import anystream.models.api.UpdateAutomationBody
import anystream.service.acquisition.AutomationOverview
import anystream.service.acquisition.WantedLists
import anystream.util.DEVICE_ONLY
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import org.drewcarlson.ktor.permissions.withAnyPermission
import org.drewcarlson.ktor.permissions.withPermission
import kotlin.time.Clock

/** Whether the server downloads movies and episodes by itself. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class AutomationRoutes(
    private val automation: AutomationState,
    private val overview: AutomationOverview,
    private val lists: WantedLists,
    private val userAccessDao: UserAccessDao,
    private val clock: Clock,
) : RoutingController {
    override fun init(parent: Route) {
        parent.authenticate {
            // The setting and the downloads both show it.
            withAnyPermission(Permission.ManageTorrents, Permission.ConfigureSystem) {
                get("/automation") { answerOverview() }
            }
            withPermission(Permission.ManageTorrents) {
                post("/automation/pause") { pause() }
                post("/automation/resume") {
                    automation.resume()
                    answerOverview()
                }
            }
        }
        // A stolen key must not make the server download anything by itself.
        parent.authenticate(DEVICE_ONLY) {
            withPermission(Permission.ConfigureSystem) {
                get("/automation/preview") { answerAcquisition { lists.preview(contentAccess(userAccessDao)) } }
                put("/automation") { update() }
            }
        }
    }

    private suspend fun RoutingContext.answerOverview() =
        answerAcquisition { overview.describe(Requester(currentUserId(), contentAccess(userAccessDao))) }

    private suspend fun RoutingContext.pause() {
        val body = receiveAcquisitionBody<PauseAutomationBody>() ?: return
        val resumeAt = body.resumeAt
        if (resumeAt != null && resumeAt <= clock.now()) return call.respond(UnprocessableEntity)
        automation.pause(resumeAt, currentUserId())
        answerOverview()
    }

    private suspend fun RoutingContext.update() {
        val body = receiveAcquisitionBody<UpdateAutomationBody>() ?: return
        // One that only newer servers know.
        val mode = body.mode ?: return call.respond(UnprocessableEntity)
        automation.setMode(mode, body.includesMissing)
        answerOverview()
    }
}
