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

import anystream.db.SettingsDao
import anystream.di.ServerScope
import anystream.json
import anystream.models.Permission
import anystream.models.ReleaseProviderId
import anystream.models.api.NewReleaseProviderBody
import anystream.models.api.ReleaseProviderBody
import anystream.models.api.ReleaseProvidersResponse
import anystream.service.acquisition.ProviderSettings
import anystream.settings.ServerSettings
import anystream.util.DEVICE_ONLY
import anystream.util.respondTaggedJson
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.Created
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import org.drewcarlson.ktor.permissions.withPermission

/** The settings of the sites that are searched for releases. What signs in is never part of an answer. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class ReleaseProviderRoutes(
    private val settings: ProviderSettings,
    private val settingsDao: SettingsDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.authenticate(DEVICE_ONLY) {
            withPermission(Permission.ConfigureSystem) {
                route("/release-providers") {
                    get { call.respond(ReleaseProvidersResponse(settings.findAll())) }
                    get("/catalog") { respondTaggedJson(settings.findCatalogJson(settingsDao.get(ServerSettings.Language))) }
                    post {
                        val body = receiveNew() ?: return@post
                        call.respond(Created, settings.add(body) ?: return@post call.respond(NotFound))
                    }
                    post("/check") {
                        val body = receiveNew() ?: return@post
                        call.respond(settings.check(body) ?: return@post call.respond(NotFound))
                    }
                    route("/{id}") {
                        put {
                            val (body, isOlderApp) = receiveSettings() ?: return@put
                            call.respond(settings.update(id(), body, isOlderApp) ?: return@put call.respond(NotFound))
                        }
                        delete { call.respond(if (settings.remove(id())) NoContent else NotFound) }
                        post("/check") {
                            val (body, isOlderApp) = receiveSettings() ?: return@post
                            call.respond(settings.check(id(), body, isOlderApp) ?: return@post call.respond(NotFound))
                        }
                    }
                }
            }
        }
    }

    private fun RoutingContext.id() = ReleaseProviderId(call.parameters.getOrFail("id"))

    /** Null when something is wrong with them, which was answered then. Also has whether they are from an app that only knows keys. */
    private suspend fun RoutingContext.receiveSettings(): Pair<ReleaseProviderBody, Boolean>? {
        val content = receiveObject()
        val isOlderApp = content != null && ReleaseProviderBody::credentials.name !in content
        val body = content?.readOrNull<ReleaseProviderBody>()
        return checked(body) { settings.findProblem(id(), it, isOlderApp) }?.let { it to isOlderApp }
    }

    private suspend fun RoutingContext.receiveNew(): NewReleaseProviderBody? =
        checked(receiveObject()?.readOrNull<NewReleaseProviderBody>()) { settings.findProblem(it) }

    private suspend fun <T : Any> RoutingContext.checked(
        body: T?,
        findProblem: suspend (T) -> String?,
    ): T? {
        val problem = if (body == null) "The settings aren't valid" else findProblem(body)
        if (problem == null) return body
        call.respond(UnprocessableEntity, problem)
        return null
    }

    /** The error could contain a password, and must not get into the log. */
    private suspend fun RoutingContext.receiveObject(): JsonObject? =
        try {
            call.receive<JsonObject>()
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            null
        }

    private inline fun <reified T : Any> JsonObject.readOrNull(): T? =
        try {
            json.decodeFromJsonElement<T>(this)
        } catch (_: IllegalArgumentException) {
            null
        }
}
