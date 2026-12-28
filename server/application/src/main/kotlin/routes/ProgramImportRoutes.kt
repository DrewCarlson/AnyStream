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

import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.models.ImportSourceId
import anystream.models.Permission
import anystream.models.api.ConnectProgramBody
import anystream.models.api.HandOverBody
import anystream.models.api.ImportProgramBody
import anystream.models.api.PreviewProgramBody
import anystream.models.api.ProgramPreviewGroup
import anystream.service.imports.ImportException
import anystream.service.imports.programs.PreviewStart
import anystream.service.imports.programs.ProgramHandover
import anystream.service.imports.programs.ProgramImports
import anystream.util.DEVICE_ONLY
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.Accepted
import io.ktor.http.HttpStatusCode.Companion.Conflict
import io.ktor.http.HttpStatusCode.Companion.NoContent
import io.ktor.http.HttpStatusCode.Companion.NotFound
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
import io.ktor.server.util.getOrFail
import org.drewcarlson.ktor.permissions.withPermission

/** Only for administrators, as it changes what the server downloads and reads from other addresses. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class ProgramImportRoutes(
    private val imports: ProgramImports,
    private val handover: ProgramHandover,
    private val userAccessDao: UserAccessDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.authenticate(DEVICE_ONLY) {
            withPermission(Permission.Global) {
                route("/admin/program-imports") {
                    get { call.respond(imports.findSources()) }
                    post("/connect") {
                        val body = receiveOrNull<ConnectProgramBody>() ?: return@post call.respond(UnprocessableEntity)
                        explainFailure { call.respond(imports.connect(body, userId())) }
                    }
                    delete("/connections/{connectionId}") {
                        imports.disconnect(call.parameters.getOrFail("connectionId"), userId())
                        call.respond(OK)
                    }
                    delete("/run") {
                        imports.cancel()
                        call.respond(OK)
                    }
                    addPreviewRoutes()
                    addSourceRoutes()
                }
            }
        }
    }

    private fun Route.addPreviewRoutes() {
        route("/preview") {
            get {
                val preview = imports.findPreview()
                if (preview == null) call.respond(NoContent) else call.respond(preview)
            }
            post {
                val body = receiveOrNull<PreviewProgramBody>() ?: return@post call.respond(UnprocessableEntity)
                explainFailure {
                    val status = when (imports.startPreview(body, userId())) {
                        PreviewStart.STARTED -> Accepted
                        PreviewStart.BUSY -> Conflict
                        PreviewStart.NOT_CONNECTED -> NotFound
                    }
                    call.respond(status)
                }
            }
            get("/titles") {
                val parameters = call.request.queryParameters
                val group = parameters["group"]?.let { name ->
                    ProgramPreviewGroup.entries.find { it.name == name } ?: return@get call.respond(UnprocessableEntity)
                }
                val page = imports.findPreviewTitles(group, parameters["query"], parameters["cursor"])
                if (page == null) call.respond(NotFound) else call.respond(page)
            }
            post("/import") {
                val body = receiveOrNull<ImportProgramBody>() ?: return@post call.respond(UnprocessableEntity)
                call.respond(if (imports.startImport(body, userId())) Accepted else Conflict)
            }
        }
    }

    private fun Route.addSourceRoutes() {
        route("/{sourceId}") {
            delete {
                explainFailure { call.respond(if (imports.delete(sourceId())) OK else NotFound) }
            }
            get("/problems") {
                val problems = imports.findProblems(sourceId())
                if (problems == null) call.respond(NotFound) else call.respond(problems)
            }
            get("/handover") {
                val info = handover.find(sourceId(), contentAccess(userAccessDao))
                if (info == null) call.respond(NotFound) else call.respond(info)
            }
            post("/handover") {
                val body = receiveOrNull<HandOverBody>() ?: return@post call.respond(UnprocessableEntity)
                explainFailure { call.respond(if (handover.handOver(sourceId(), body)) OK else NotFound) }
            }
            delete("/handover") {
                explainFailure { call.respond(if (handover.handBack(sourceId())) OK else NotFound) }
            }
        }
    }

    private fun RoutingContext.userId() = checkNotNull(currentUserId())

    private fun RoutingContext.sourceId() = ImportSourceId(call.parameters.getOrFail("sourceId"))

    /** The error would contain the key, and must not get into the log. */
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
