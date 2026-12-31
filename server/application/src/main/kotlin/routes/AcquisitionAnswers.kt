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
import anystream.acquisition.FileChoiceException
import anystream.acquisition.download.DownloadClientException
import anystream.acquisition.download.toModel
import anystream.models.RequestIssue
import anystream.models.RequestProblem
import anystream.models.api.AcquisitionError
import anystream.models.api.AcquisitionProblem
import anystream.models.api.ChooseFileConflict
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.RequestError
import anystream.service.acquisition.ChooseFileConflictException
import anystream.service.acquisition.ClientDownloadsException
import anystream.service.acquisition.InvalidWantedTitleException
import anystream.service.acquisition.OutdatedPreviewException
import io.ktor.http.HttpStatusCode
import io.ktor.http.HttpStatusCode.Companion.BadGateway
import io.ktor.http.HttpStatusCode.Companion.BadRequest
import io.ktor.http.HttpStatusCode.Companion.Conflict
import io.ktor.http.HttpStatusCode.Companion.Forbidden
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.PayloadTooLarge
import io.ktor.http.HttpStatusCode.Companion.TooManyRequests
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.plugins.PayloadTooLargeException
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.RoutingContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private const val MAX_CAUSES = 10

/** Something isn't possible with a request of a user. */
class RequestException(
    val problem: RequestProblem,
    val serverIssue: RequestIssue? = null,
) : Exception("Request: $problem")

/**
 * Answers with the result of the [request], or with an [AcquisitionError] that says why it didn't work. An outdated preview is answered
 * with the present one, a file that can't be chosen with its episodes, and what isn't possible with a request with a [RequestError].
 * When one of several files has to be chosen first, they are the answer.
 */
internal suspend inline fun <reified T : Any> RoutingContext.answerAcquisition(
    status: HttpStatusCode? = null,
    request: () -> T,
) {
    val result = try {
        request()
    } catch (e: AcquisitionException) {
        return call.respond(e.problem.status, e.toError())
    } catch (e: DownloadClientException) {
        return call.respond(BadGateway, AcquisitionError(AcquisitionProblem.CLIENT, e.problem.toModel()))
    } catch (e: ClientDownloadsException) {
        return call.respond(e.problem.sourceStatus, AcquisitionError(AcquisitionProblem.CLIENT, e.problem))
    } catch (e: RequestException) {
        return call.respond(e.problem.status, RequestError(e.problem, e.serverIssue))
    } catch (e: OutdatedPreviewException) {
        return call.respond(Conflict, e.preview)
    } catch (e: FileChoiceException) {
        return call.respond(Conflict, e.choice)
    } catch (e: ChooseFileConflictException) {
        return call.respond(Conflict, ChooseFileConflict(e.episodes))
    } catch (_: InvalidWantedTitleException) {
        return call.respond(UnprocessableEntity)
    }
    if (status == null) call.respond(result) else call.respond(status, result)
}

internal fun AcquisitionException.toError() =
    AcquisitionError(problem, providerProblem = providerProblem, refusal = refusal, refused = refused)

/** Null when it can't be read, which was answered then. */
internal suspend inline fun <reified T : Any> RoutingContext.receiveAcquisitionBody(): T? {
    val problem = try {
        return call.receive<T>()
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        e
    }
    if (problem.isTooLarge()) {
        call.respond(PayloadTooLarge, AcquisitionError(AcquisitionProblem.CLIENT, ClientDownloadsProblem.FILE_TOO_LARGE))
    } else {
        call.respond(UnprocessableEntity)
    }
    return null
}

/** False without the parameter [name]. Null when it's neither true nor false, which was answered then. */
internal suspend fun RoutingContext.flagParameter(name: String): Boolean? {
    val value = call.request.queryParameters[name] ?: return false
    val flag = value.toBooleanStrictOrNull()
    if (flag == null) call.respond(UnprocessableEntity)
    return flag
}

internal fun Throwable.isTooLarge(): Boolean = generateSequence(this) { it.cause }.take(MAX_CAUSES).any { it is PayloadTooLargeException }

internal val AcquisitionProblem.status: HttpStatusCode
    get() = when (this) {
        AcquisitionProblem.DOWNLOAD_NOT_FOUND,
        AcquisitionProblem.TITLE_NOT_FOUND,
        AcquisitionProblem.EPISODES_NOT_FOUND,
        AcquisitionProblem.FILE_GONE,
        AcquisitionProblem.SEARCH_NOT_FOUND,
        -> NotFound

        AcquisitionProblem.LIBRARY_NOT_ALLOWED -> Forbidden

        AcquisitionProblem.ALREADY_DOWNLOADING,
        AcquisitionProblem.NOT_POSSIBLE_NOW,
        AcquisitionProblem.FILE_EXISTS,
        AcquisitionProblem.FILE_IN_USE,
        AcquisitionProblem.FILES_SHARED,
        AcquisitionProblem.FILES_MAYBE_SHARED,
        AcquisitionProblem.LIBRARY_DISCONNECTED,
        AcquisitionProblem.NOT_WRITABLE,
        AcquisitionProblem.IMPORT_RUNNING,
        AcquisitionProblem.RELEASE_REFUSED,
        AcquisitionProblem.FILES_CHANGED,
        -> Conflict

        AcquisitionProblem.PROVIDER_UNREACHABLE,
        AcquisitionProblem.CLIENT,
        AcquisitionProblem.RELEASE_NOT_LOADED,
        -> BadGateway

        AcquisitionProblem.TITLE_NOT_SUPPORTED,
        AcquisitionProblem.LIBRARY_REQUIRED,
        -> BadRequest
    }

internal val RequestProblem.status: HttpStatusCode
    get() = when (this) {
        RequestProblem.REQUEST_NOT_FOUND,
        RequestProblem.TITLE_NOT_FOUND,
        -> NotFound

        RequestProblem.ALREADY_HERE,
        RequestProblem.NOT_REQUESTABLE,
        RequestProblem.ALREADY_DECIDED,
        RequestProblem.DOWNLOAD_STARTED,
        RequestProblem.NO_LIBRARY,
        RequestProblem.NOT_ALLOWED,
        RequestProblem.NO_ACCESS,
        -> Conflict

        RequestProblem.TOO_MANY -> TooManyRequests

        RequestProblem.PROVIDER_UNREACHABLE -> BadGateway
    }

/** What is wrong with a link or file isn't the fault of a client. */
internal val ClientDownloadsProblem.sourceStatus: HttpStatusCode
    get() = when (this) {
        ClientDownloadsProblem.FILE_TOO_LARGE -> PayloadTooLarge
        ClientDownloadsProblem.INVALID_SOURCE, ClientDownloadsProblem.NOT_LOADED -> UnprocessableEntity
        else -> BadGateway
    }
