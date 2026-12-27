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
import anystream.models.DownloadClientId
import anystream.models.Permission
import anystream.models.api.AddClientDownloadBody
import anystream.models.api.ClientDownloadsError
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.MAX_DOWNLOAD_FILE_BYTES
import anystream.service.acquisition.ClientDownloads
import anystream.service.acquisition.ClientDownloadsException
import anystream.util.contentAccess
import anystream.util.limitBody
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode
import io.ktor.http.HttpStatusCode.Companion.Conflict
import io.ktor.http.HttpStatusCode.Companion.Forbidden
import io.ktor.http.HttpStatusCode.Companion.NoContent
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.PayloadTooLarge
import io.ktor.http.HttpStatusCode.Companion.ServiceUnavailable
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.plugins.PayloadTooLargeException
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.util.getOrFail
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.drewcarlson.ktor.permissions.withPermission

/** Files are sent in Base64, which needs a third more. */
private const val MAX_BODY_BYTES = MAX_DOWNLOAD_FILE_BYTES / 3 * 4 + 1024 * 1024L
private const val MAX_CAUSES = 10

/** The downloads in the download clients. [DownloadRoutes] are for titles that are saved on a device. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class ClientDownloadRoutes(
    private val downloads: ClientDownloads,
    private val userAccessDao: UserAccessDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.authenticate {
            withPermission(Permission.ManageTorrents) {
                route("/client-downloads") {
                    get { answer { downloads.findAll() } }
                    post { addDownload() }
                    route("/{clientId}/{id}") {
                        get("/files") { answer { downloads.findFiles(clientId(), id()) } }
                        post("/pause") { change { downloads.pause(clientId(), id()) } }
                        post("/resume") { change { downloads.resume(clientId(), id()) } }
                        delete { removeDownload() }
                    }
                }
            }
        }
    }

    private fun RoutingContext.clientId() = DownloadClientId(call.parameters.getOrFail("clientId"))

    private fun RoutingContext.id() = call.parameters.getOrFail("id")

    private suspend fun RoutingContext.addDownload() {
        call.limitBody(MAX_BODY_BYTES)
        val body = try {
            call.receive<AddClientDownloadBody>()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            val isTooLarge = generateSequence<Throwable>(e) { it.cause }.take(MAX_CAUSES).any { it is PayloadTooLargeException }
            if (!isTooLarge) return call.respond(UnprocessableEntity)
            return call.respond(PayloadTooLarge, ClientDownloadsError(ClientDownloadsProblem.FILE_TOO_LARGE))
        }
        answer { downloads.add(body) }
    }

    private suspend fun RoutingContext.removeDownload() {
        val withFiles = when (val value = call.request.queryParameters["withFiles"]) {
            null -> false
            else -> value.toBooleanStrictOrNull() ?: return call.respond(UnprocessableEntity)
        }
        change { downloads.remove(clientId(), id(), withFiles) }
    }

    private suspend fun RoutingContext.change(request: suspend () -> Unit) {
        answer {
            request()
            NoContent
        }
    }

    /** Nobody knows the library or the age limit of what others have added, so users with limits can't see any of it. */
    private suspend inline fun <reified T : Any> RoutingContext.answer(request: () -> T) {
        if (contentAccess(userAccessDao).isLimited) return call.respond(Forbidden)
        val result = try {
            request()
        } catch (e: ClientDownloadsException) {
            return call.respond(e.problem.status, ClientDownloadsError(e.problem))
        }
        call.respond(result)
    }

    private val ClientDownloadsProblem.status: HttpStatusCode
        get() = when (this) {
            ClientDownloadsProblem.NOT_CONFIGURED,
            ClientDownloadsProblem.UNREACHABLE,
            ClientDownloadsProblem.LOGIN_REFUSED,
            ClientDownloadsProblem.KEY_TOO_LIMITED,
            ClientDownloadsProblem.VERSION_TOO_OLD,
            ClientDownloadsProblem.UNEXPECTED_ANSWER,
            -> ServiceUnavailable

            ClientDownloadsProblem.INVALID_SOURCE,
            ClientDownloadsProblem.NOT_LOADED,
            ClientDownloadsProblem.REFUSED,
            ClientDownloadsProblem.FILES_NOT_DELETED,
            ClientDownloadsProblem.NOT_SUPPORTED,
            -> UnprocessableEntity

            ClientDownloadsProblem.FILE_TOO_LARGE -> PayloadTooLarge

            ClientDownloadsProblem.ALREADY_ADDED -> Conflict

            ClientDownloadsProblem.NOT_FOUND -> NotFound
        }
}
