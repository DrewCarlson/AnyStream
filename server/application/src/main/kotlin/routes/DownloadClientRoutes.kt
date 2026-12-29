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

import anystream.acquisition.tracking.AcquisitionTracker
import anystream.di.ServerScope
import anystream.models.DownloadClientId
import anystream.models.DownloadClientType
import anystream.models.Permission
import anystream.models.api.DownloadClientBody
import anystream.models.api.DownloadClientInfo
import anystream.models.api.DownloadClientsResponse
import anystream.models.api.limitsOf
import anystream.service.acquisition.DownloadSettings
import anystream.service.acquisition.LibraryImportChecks
import anystream.service.acquisition.findProblem
import anystream.util.DEVICE_ONLY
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
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.util.getOrFail
import org.drewcarlson.ktor.permissions.withPermission

/** The settings of the download clients. Their passwords and keys are never part of an answer. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class DownloadClientRoutes(
    private val settings: DownloadSettings,
    private val importChecks: LibraryImportChecks,
    private val tracker: AcquisitionTracker,
) : RoutingController {
    override fun init(parent: Route) {
        parent.authenticate(DEVICE_ONLY) {
            withPermission(Permission.ConfigureSystem) {
                route("/download-clients") {
                    get { call.respond(DownloadClientsResponse(settings.findAll(), DownloadClientType.entries.map(::limitsOf))) }
                    post { receiveClient()?.let { answerChanged(settings.create(it)) } }
                    post("/check") { receiveClient()?.let { call.respond(settings.check(it)) } }
                    route("/{id}") {
                        put { updateClient() }
                        delete { deleteClient() }
                    }
                }
            }
        }
    }

    private fun RoutingContext.id() = DownloadClientId(call.parameters.getOrFail("id"))

    private suspend fun RoutingContext.updateClient() {
        val body = receiveClient(id()) ?: return
        answerChanged(settings.update(id(), body) ?: return call.respond(NotFound))
    }

    private suspend fun RoutingContext.deleteClient() {
        if (!settings.delete(id())) return call.respond(NotFound)
        // Its downloads show at once that nobody follows them anymore.
        tracker.wake()
        call.respond(NoContent)
    }

    private suspend fun RoutingContext.answerChanged(client: DownloadClientInfo) {
        importChecks.request()
        call.respond(client)
    }

    /** Answers itself and returns null when something is wrong with it. */
    private suspend fun RoutingContext.receiveClient(id: DownloadClientId? = null): DownloadClientBody? {
        val body = runCatching { call.receive<DownloadClientBody>() }.getOrNull()
        val stored = id ?: body?.id
        val problem = when {
            body == null -> "The settings aren't valid"

            else -> body.settings.findProblem()
                ?: "Enter the password or API key again, because the address or type has changed".takeIf {
                    stored != null && settings.needsLogin(stored, body)
                }
        }
        if (problem == null) return body
        call.respond(UnprocessableEntity, problem)
        return null
    }
}
