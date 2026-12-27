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
import anystream.models.api.SettingActionRequest
import anystream.models.api.SettingChanges
import anystream.models.api.SettingUpdateRequest
import anystream.service.settings.OldSettings
import anystream.service.settings.SettingsService
import anystream.util.DEVICE_ONLY
import anystream.util.respondTaggedJson
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.HttpStatusCode.Companion.BadRequest
import io.ktor.http.HttpStatusCode.Companion.Conflict
import io.ktor.http.HttpStatusCode.Companion.Forbidden
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.*
import kotlinx.serialization.json.Json
import org.drewcarlson.ktor.permissions.withPermission

/** Leaves out what has its default, which is most of it. */
private val compactJson = Json { encodeDefaults = false }

@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class SettingsRoutes(
    private val settings: SettingsService,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/settings") {
            // Everybody gets the pages, without what they can't see.
            authenticate {
                get("/pages") { respondTaggedJson(compactJson.encodeToString(settings.getPages(findPermissions()))) }
                get("/values") { respondCompact(settings.getValues(findPermissions())) }
                withPermission(Permission.ConfigureSystem) {
                    get { call.respond(settings.findOld(tier = call.parameters["tier"])) }
                    get("/{key}") { getOldSetting() }
                }
            }
            // Some decide who can watch without a login, which would outlive a revoked key.
            authenticate(DEVICE_ONLY) {
                put("/values") {
                    val changes = receiveBody<SettingChanges>() ?: return@put call.respond(BadRequest)
                    respondResult(settings.save(findPermissions(), changes.changes))
                }
                post("/actions/{id}") {
                    val action = call.parameters["id"] ?: return@post call.respond(NotFound)
                    val request = receiveBody<SettingActionRequest>() ?: return@post call.respond(BadRequest)
                    respondResult(settings.tryOut(findPermissions(), action, request))
                }
                withPermission(Permission.ConfigureSystem) {
                    route("/{key}") {
                        put {
                            val request = receiveBody<SettingUpdateRequest>() ?: return@put call.respond(BadRequest)
                            changeOldSetting { settings.updateOld(it, request.value) }
                        }
                        post("/reset") { changeOldSetting(settings::resetOld) }
                    }
                }
            }
        }
    }

    private fun RoutingContext.findPermissions(): Set<Permission> = checkNotNull(call.principal<UserSession>()).permissions

    /** Null when it isn't valid. The message of the exception, which would be logged, has the text and maybe a secret. */
    private suspend inline fun <reified T : Any> RoutingContext.receiveBody(): T? =
        try {
            call.receive<T>()
        } catch (_: BadRequestException) {
            null
        }

    private suspend inline fun <reified T> RoutingContext.respondCompact(
        value: T,
        status: HttpStatusCode = HttpStatusCode.OK,
    ) {
        call.response.header(HttpHeaders.CacheControl, "private, no-store")
        call.respondText(compactJson.encodeToString(value), ContentType.Application.Json, status)
    }

    private suspend fun RoutingContext.respondResult(result: SettingsService.Result) =
        when (result) {
            is SettingsService.Result.Saved -> respondCompact(result.values)
            is SettingsService.Result.Tried -> respondCompact(result.result)
            is SettingsService.Result.Rejected -> respondCompact(result.rejection, UnprocessableEntity)
            is SettingsService.Result.Changed -> respondCompact(result.rejection, Conflict)
            SettingsService.Result.Forbidden -> call.respond(Forbidden)
            SettingsService.Result.Unknown -> call.respond(NotFound)
        }

    private suspend fun RoutingContext.getOldSetting() {
        val setting = call.parameters["key"]?.let { settings.findOldByKey(it) } ?: return call.respond(NotFound)
        call.respond(setting)
    }

    private suspend fun RoutingContext.changeOldSetting(change: suspend (String) -> OldSettings.Result?) =
        when (val result = call.parameters["key"]?.let { change(it) }) {
            null -> call.respond(NotFound)
            is OldSettings.Result.Rejected -> call.respond(BadRequest, result.text)
            is OldSettings.Result.Saved -> call.respond(result.setting)
        }
}
