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

import anystream.di.ServerScope
import anystream.models.Permission
import anystream.models.api.ImportRequest
import anystream.models.api.ImportSource
import anystream.service.imports.ImportException
import anystream.service.imports.ServerImportService
import anystream.util.DEVICE_ONLY
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.Accepted
import io.ktor.http.HttpStatusCode.Companion.Conflict
import io.ktor.http.HttpStatusCode.Companion.NoContent
import io.ktor.http.HttpStatusCode.Companion.OK
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import org.drewcarlson.ktor.permissions.withPermission

/** Only for administrators, as it changes what other users have watched. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class ServerImportRoutes(
    private val imports: ServerImportService,
) : RoutingController {
    override fun init(parent: Route) {
        parent.apply {
            authenticate(DEVICE_ONLY) {
                withPermission(Permission.Global) {
                    route("/admin/import") {
                        get {
                            val status = imports.status()
                            if (status == null) call.respond(NoContent) else call.respond(status)
                        }
                        post {
                            val request = receiveOrNull<ImportRequest>() ?: return@post call.respond(UnprocessableEntity)
                            explainFailure { call.respond(if (imports.start(request)) Accepted else Conflict) }
                        }
                        delete {
                            imports.cancel()
                            call.respond(OK)
                        }
                        post("/connect") {
                            val source = receiveOrNull<ImportSource>() ?: return@post call.respond(UnprocessableEntity)
                            explainFailure { call.respond(imports.connect(source)) }
                        }
                    }
                }
            }
        }
    }

    /** The error would contain the token, and must not get into the log. */
    private suspend inline fun <reified T : Any> RoutingContext.receiveOrNull(): T? = runCatching { call.receive<T>() }.getOrNull()

    /** Answers with the reason, which is one that administrators can do something about. */
    private suspend fun RoutingContext.explainFailure(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: ImportException) {
            call.respondText(e.message, status = UnprocessableEntity)
        }
    }
}
