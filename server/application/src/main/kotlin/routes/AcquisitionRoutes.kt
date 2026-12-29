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

import anystream.acquisition.AcquisitionException
import anystream.acquisition.download.DownloadClientException
import anystream.acquisition.importing.AcquisitionFiles
import anystream.acquisition.importing.AcquisitionHistory
import anystream.acquisition.tracking.AcquisitionQueue
import anystream.acquisition.tracking.Requester
import anystream.acquisition.wanted.WantedItems
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.json
import anystream.models.AcquisitionId
import anystream.models.AcquisitionState
import anystream.models.DownloadClientId
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.RecycledFileId
import anystream.models.api.AcquisitionDetails
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AddAcquisitionBody
import anystream.models.api.AssignFilesBody
import anystream.models.api.DownloadLibrariesResponse
import anystream.models.api.FilesInTheWay
import anystream.models.api.ImportDownloadBody
import anystream.models.api.MAX_DOWNLOAD_FILE_BYTES
import anystream.models.api.PresentFilesBody
import anystream.models.api.PresentFilesResponse
import anystream.service.acquisition.ClientDownloads
import anystream.util.contentAccess
import anystream.util.limitBody
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode.Companion.Forbidden
import io.ktor.http.HttpStatusCode.Companion.NoContent
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.request.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.util.getOrFail
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import org.drewcarlson.ktor.permissions.withPermission

/** Files are sent in Base64, which needs a third more. */
private const val MAX_BODY_BYTES = MAX_DOWNLOAD_FILE_BYTES / 3 * 4 + 1024 * 1024L

/** The downloads that the server takes care of, and what became of them. [ClientDownloadRoutes] have all of the clients. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class AcquisitionRoutes(
    private val queue: AcquisitionQueue,
    private val files: AcquisitionFiles,
    private val history: AcquisitionHistory,
    private val downloads: ClientDownloads,
    private val wantedItems: WantedItems,
    private val userAccessDao: UserAccessDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.authenticate {
            withPermission(Permission.ManageTorrents) {
                route("/acquisitions") {
                    get { getQueue() }
                    post { addAcquisition() }
                    post("/present-files") { findPresentFiles() }
                    get("/libraries") { answerAcquisition { DownloadLibrariesResponse(queue.findLibraries(access())) } }
                    get("/history") { getHistory() }
                    get("/recycled") { answerAcquisition { history.findRecycled(access()) } }
                    get("/recycled/{id}/files-in-the-way") {
                        answerAcquisition { history.findInTheWay(RecycledFileId(call.parameters.getOrFail("id")), access()) }
                    }
                    post("/recycled/{id}/restore") {
                        // Older clients send nothing.
                        val hasBody = call.request.header(HttpHeaders.ContentType) != null
                        val body = if (hasBody) receiveAcquisitionBody<FilesInTheWay>() ?: return@post else FilesInTheWay()
                        change {
                            val titleId = history.restore(RecycledFileId(call.parameters.getOrFail("id")), requester(), body.files)
                            wantedItems.refresh(listOf(titleId))
                        }
                    }
                    route("/{id}") {
                        get { getDetails() }
                        delete { removeAcquisition() }
                        post("/pause") { change { queue.pause(id(), access()) } }
                        post("/resume") { change { queue.resume(id(), access()) } }
                        post("/retry") {
                            val replacesFiles = flagParameter("replace") ?: return@post
                            change {
                                // Older clients don't say which files somebody has seen.
                                if (replacesFiles) throw AcquisitionException(AcquisitionProblem.NOT_POSSIBLE_NOW)
                                queue.retry(id(), requester())
                            }
                        }
                        get("/files-in-the-way") { answerAcquisition { files.findInTheWay(id(), access()) ?: throw notFound() } }
                        post("/replace") {
                            val body = receiveAcquisitionBody<FilesInTheWay>() ?: return@post
                            change { files.replace(id(), body.files, requester()) }
                        }
                        get("/files") { answerAcquisition { files.find(id(), access()) ?: throw notFound() } }
                        put("/files") {
                            val body = receiveAcquisitionBody<AssignFilesBody>() ?: return@put
                            answerAcquisition { files.assign(id(), body.files, access()) }
                        }
                    }
                }
                get("/blocked-releases") {
                    answerAcquisition { history.findBlocked(access(), call.request.queryParameters["cursor"]) }
                }
                delete("/blocked-releases/{id}") {
                    val id = call.parameters.getOrFail("id").toIntOrNull()
                    call.respond(if (id != null && history.unblock(id, access())) NoContent else NotFound)
                }
                post("/client-downloads/{clientId}/{id}/import") { importDownload() }
            }
        }
    }

    private fun RoutingContext.id() = AcquisitionId(call.parameters.getOrFail("id"))

    private suspend fun RoutingContext.access() = contentAccess(userAccessDao)

    private suspend fun RoutingContext.requester() = Requester(currentUserId(), access())

    private fun notFound() = AcquisitionException(AcquisitionProblem.DOWNLOAD_NOT_FOUND)

    private suspend fun RoutingContext.change(request: suspend () -> Unit) {
        answerAcquisition {
            request()
            NoContent
        }
    }

    private suspend fun RoutingContext.getQueue() {
        val states = call.request.queryParameters
            .getAll("state")
            ?.flatMap { it.split(',') }
            ?.map { name -> AcquisitionState.entries.find { it.name == name } ?: return call.respond(UnprocessableEntity) }
            ?.toSet()
        answerAcquisition { queue.findAll(access(), states) }
    }

    private suspend fun RoutingContext.addAcquisition() {
        call.limitBody(MAX_BODY_BYTES)
        val body = receiveAcquisitionBody<AddAcquisitionBody>() ?: return
        answerAcquisition {
            val added = downloads.read(body.link, body.file, body.fileName)
            queue.add(added.source, added.name, body.target, requester(), body.password, body.seeds, body.replacedFiles)
        }
    }

    private suspend fun RoutingContext.findPresentFiles() {
        val body = receiveAcquisitionBody<PresentFilesBody>() ?: return
        answerAcquisition { PresentFilesResponse(queue.findPresentFiles(body.target, body.releaseTitle, access())) }
    }

    private suspend fun RoutingContext.getDetails() {
        val access = access()
        answerAcquisition {
            val acquisition = queue.find(id(), access) ?: throw notFound()
            val content = try {
                files.find(id(), access)?.files
            } catch (_: DownloadClientException) {
                // Everything else can be shown without the client.
                null
            }
            AcquisitionDetails(acquisition, content.orEmpty(), history.findOf(id(), access))
        }
    }

    private suspend fun RoutingContext.removeAcquisition() {
        val withFiles = flagParameter("withFiles") ?: return
        val isBlocked = flagParameter("block") ?: return
        change { queue.remove(id(), withFiles, isBlocked, requester()) }
    }

    private suspend fun RoutingContext.getHistory() {
        val parameters = call.request.queryParameters
        answerAcquisition { history.find(access(), parameters["metadataId"]?.let(::MetadataId), parameters["cursor"]) }
    }

    /** Nobody knows the library or the age limit of what is in a client, so it's only for users without limits. */
    private suspend fun RoutingContext.importDownload() {
        if (access().isLimited) return call.respond(Forbidden)
        val content = receiveAcquisitionBody<JsonObject>() ?: return
        val body = try {
            // Older clients only send the target.
            if ("target" in content) json.decodeFromJsonElement(content) else ImportDownloadBody(json.decodeFromJsonElement(content))
        } catch (_: IllegalArgumentException) {
            return call.respond(UnprocessableEntity)
        }
        val clientId = DownloadClientId(call.parameters.getOrFail("clientId"))
        answerAcquisition { queue.assign(clientId, call.parameters.getOrFail("id"), body.target, requester(), body.replacedFiles) }
    }
}
