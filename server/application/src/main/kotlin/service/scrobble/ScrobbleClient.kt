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
package anystream.service.scrobble

import anystream.db.QueuedScrobble
import anystream.di.ServerScope
import anystream.models.api.ScrobbleService
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private val TIMEOUT = 20.seconds

/** @param message is shown to the user, without anything that is secret. */
class ScrobbleException(
    override val message: String,
    val reason: Reason,
    /** How long the service wants to be left alone. */
    val retryAfter: Duration? = null,
    /** The service doesn't accept the keys of the server. */
    val isKeyRejected: Boolean = false,
) : Exception(message) {
    enum class Reason {
        /** It can work later. */
        UNAVAILABLE,

        /** The user has to connect the account again. */
        LOGIN,

        /** The service never accepts these titles. */
        TITLES,
    }
}

/** An account that can be used from now on. */
class ConnectedAccount(
    val name: String,
    val credentials: String,
)

interface ScrobbleClient {
    /** Whether the administrator has entered what is needed. */
    suspend fun isAvailable(): Boolean

    /** @return the new credentials when the old ones expire soon. */
    suspend fun refresh(credentials: String): String? = null

    suspend fun send(
        credentials: String,
        scrobbles: List<QueuedScrobble>,
    )
}

/** For services where the user allows the connection on a page. */
interface PageLoginClient : ScrobbleClient {
    class Page(
        val url: String,
        /** What the user enters there. */
        val code: String?,
        /** For [finishLogin]. */
        val secret: String,
        val interval: Duration,
    )

    suspend fun startLogin(): Page

    /** @return null as long as the user has not decided. */
    suspend fun finishLogin(secret: String): ConnectedAccount?
}

class ScrobbleAnswer(
    val status: HttpStatusCode,
    val body: String,
    val retryAfter: Duration?,
)

/** Never tells an address or header in its problems, as some have a token. */
@SingleIn(ServerScope::class)
@Inject
class ScrobbleHttp(
    http: HttpClient,
) {
    private val http = http.config {
        followRedirects = false
        expectSuccess = false
        install(HttpTimeout) {
            requestTimeoutMillis = TIMEOUT.inWholeMilliseconds
            connectTimeoutMillis = TIMEOUT.inWholeMilliseconds
            socketTimeoutMillis = TIMEOUT.inWholeMilliseconds
        }
    }

    suspend fun request(
        service: ScrobbleService,
        configure: HttpRequestBuilder.() -> Unit,
    ): ScrobbleAnswer =
        try {
            val response = http.request {
                header(HttpHeaders.UserAgent, "AnyStream")
                configure()
            }
            val wait = response.headers[HttpHeaders.RetryAfter] ?: response.headers["X-RateLimit-Reset-In"]
            ScrobbleAnswer(response.status, response.bodyAsText(), wait?.toDoubleOrNull()?.seconds)
        } catch (e: CancellationException) {
            // Timeouts can look like the end of the server.
            currentCoroutineContext().ensureActive()
            throw unavailable(service)
        } catch (_: Exception) {
            throw unavailable(service)
        }
}

internal fun unavailable(
    service: ScrobbleService,
    retryAfter: Duration? = null,
) = ScrobbleException("Couldn't reach ${service.label}.", ScrobbleException.Reason.UNAVAILABLE, retryAfter)

internal fun loginRejected(service: ScrobbleService) =
    ScrobbleException("${service.label} ended the connection. Connect again.", ScrobbleException.Reason.LOGIN)

internal fun titlesRejected(service: ScrobbleService) =
    ScrobbleException("${service.label} rejected the titles.", ScrobbleException.Reason.TITLES)

internal fun keyRejected(service: ScrobbleService) =
    ScrobbleException(
        "${service.label} rejected the keys in the server settings. Ask an administrator to check them.",
        ScrobbleException.Reason.UNAVAILABLE,
        isKeyRejected = true,
    )

internal val answerJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

internal inline fun <reified T> ScrobbleAnswer.decode(service: ScrobbleService): T =
    try {
        answerJson.decodeFromString<T>(body)
    } catch (_: IllegalArgumentException) {
        throw unavailable(service)
    }
