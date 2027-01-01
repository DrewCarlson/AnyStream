/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
package anystream.client.api

import anystream.client.AdaptiveProtocolPlugin
import anystream.client.AnyStreamClientException
import anystream.client.OmitSessionAttribute
import anystream.client.ServerUrlAttribute
import anystream.client.SessionManager
import anystream.client.deviceInfo
import anystream.client.json
import anystream.models.ServerValidation
import anystream.models.api.CLIENT_HEADER
import anystream.models.api.DEVICE_HEADER
import io.ktor.client.HttpClient
import io.ktor.client.call.HttpClientCall
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.cookies.AcceptAllCookiesStorage
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.Logger
import io.ktor.client.plugins.logging.Logging
import io.ktor.client.plugins.logging.SIMPLE
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.HttpRequestPipeline
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.head
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.HttpResponsePipeline
import io.ktor.client.statement.bodyAsText
import io.ktor.http.Headers
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.http.HttpStatusCode.Companion.OK
import io.ktor.http.HttpStatusCode.Companion.Unauthorized
import io.ktor.http.Url
import io.ktor.http.encodeURLParameter
import io.ktor.http.isSuccess
import io.ktor.http.path
import io.ktor.http.takeFrom
import io.ktor.serialization.kotlinx.KotlinxWebsocketSerializationConverter
import io.ktor.serialization.kotlinx.json.json
import io.ktor.util.AttributeKey
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.InternalAPI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private val KEY_INTERNAL_ERROR = AttributeKey<Throwable>("INTERNAL_ERROR")

private const val PAGE = "page"
private const val QUERY = "query"

/** The same for every way to write an address. Only its protocol, host and port can be written in capitals. */
internal fun cleanServerUrl(text: String): String {
    val url = text.trim().trimEnd('/')
    val protocolEnd = url.indexOf("://")
    if (protocolEnd < 0) return url
    val loginStart = protocolEnd + "://".length
    val hostEnd = url.indexOfAny(charArrayOf('/', '?', '#'), loginStart).let { if (it < 0) url.length else it }
    val hostStart = maxOf(loginStart, url.lastIndexOf('@', hostEnd - 1) + 1)
    return url.substring(0, protocolEnd).lowercase() +
        url.substring(protocolEnd, hostStart) +
        url.substring(hostStart, hostEnd).lowercase() +
        url.substring(hostEnd)
}

class AnyStreamApiCore(
    serverUrl: String?,
    httpClient: HttpClient,
    internal val sessionManager: SessionManager,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    /** Also logs what the user searches for, so only builds for developers do it. */
    isLoggingRequests: Boolean = false,
) {
    companion object {
        const val SESSION_KEY = "as-user-session"
    }

    internal val scope = CoroutineScope(dispatcher + SupervisorJob())
    private val serverUrlInternal = MutableStateFlow(serverUrl ?: sessionManager.fetchServerUrl())

    val serverUrlFlow: StateFlow<String?> = serverUrlInternal.asStateFlow()
    var serverUrl: String?
        get() = serverUrlInternal.value
        private set(value) {
            val trimmedUrl = value?.trimEnd('/') ?: run {
                serverUrlInternal.update { null }
                return
            }
            serverUrlInternal.update { trimmedUrl }
        }

    val http = httpClient.config {
        install(HttpCookies) {
            storage = AcceptAllCookiesStorage()
        }
        install(ContentNegotiation) {
            json(json)
        }
        if (isLoggingRequests) {
            install(Logging) {
                logger = Logger.SIMPLE
                level = LogLevel.INFO
            }
        }
        WebSockets {
            contentConverter = KotlinxWebsocketSerializationConverter(json)
        }
        install(AdaptiveProtocolPlugin)
        defaultRequest {
            this@AnyStreamApiCore.serverUrl?.let { currentServerUrl ->
                if (attributes.contains(ServerUrlAttribute)) return@let
                attributes.put(ServerUrlAttribute, currentServerUrl)
                url {
                    takeFrom(currentServerUrl)
                }
            }
            headers {
                sessionManager.fetchToken()?.let { token ->
                    header(SESSION_KEY, token)
                }
                deviceInfo?.let {
                    header(DEVICE_HEADER, it.name.encodeURLParameter())
                    header(CLIENT_HEADER, it.client.encodeURLParameter())
                }
            }
        }
        install("ErrorTransformer") {
            requestPipeline.intercept(HttpRequestPipeline.State) {
                try {
                    proceed()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    val responseData = HttpResponseData(
                        statusCode = HttpStatusCode(-1, ""),
                        requestTime = GMTDate(),
                        body = ByteReadChannel(byteArrayOf()),
                        callContext = context.executionContext,
                        headers = Headers.Empty,
                        version = HttpProtocolVersion.HTTP_1_0,
                    )
                    context.attributes.put(KEY_INTERNAL_ERROR, e)
                    @OptIn(InternalAPI::class)
                    subject = HttpClientCall(this@install, context.build(), responseData)
                    proceed()
                }
            }
        }
        install("TokenHandler") {
            requestPipeline.intercept(HttpRequestPipeline.State) {
                if (context.attributes.contains(OmitSessionAttribute)) {
                    context.headers.remove(SESSION_KEY)
                }
            }
            responsePipeline.intercept(HttpResponsePipeline.Receive) {
                // The session of another server must not be sent to the current one.
                if (context.request.attributes.contains(OmitSessionAttribute)) return@intercept
                // An answer for the session before must not change the one that replaced it.
                val sentToken = context.request.headers[SESSION_KEY]
                context.response.headers[SESSION_KEY]?.let { token ->
                    if (token != sentToken) sessionManager.replaceToken(sentToken, token)
                }
                if (context.response.status == Unauthorized && sentToken != null) sessionManager.expire(sentToken)
            }
        }
    }

    internal val cache = RequestCache(this, sessionManager.dataStore)

    /** Calls [action] each time another user is signed in, or nobody any more. */
    internal fun onUserChange(action: () -> Unit) {
        val initial = sessionManager.fetchUser()?.id
        scope.launch {
            sessionManager.userFlow
                .map { it?.id }
                .distinctUntilChanged()
                .dropWhile { it == initial }
                .collect { action() }
        }
    }

    internal fun replaceServerUrl(serverUrl: String) {
        if (isCurrentServer(serverUrl)) return
        val newUrl = cleanServerUrl(serverUrl)
        this.serverUrl = newUrl
        sessionManager.writeServerUrl(newUrl)
    }

    /** Also when its address is written in another way. */
    fun isCurrentServer(serverUrl: String): Boolean = this.serverUrl?.let(::cleanServerUrl) == cleanServerUrl(serverUrl)

    suspend fun verifyAndSetServerUrl(serverUrl: String): ServerValidation {
        val candidateUrl = cleanServerUrl(serverUrl)
        if (!candidateUrl.startsWith("http://") && !candidateUrl.startsWith("https://")) {
            return ServerValidation.INVALID
        }
        return try {
            val request = http.head {
                url.takeFrom(candidateUrl)
                url.path("api", "users", "auth-types")
                attributes[ServerUrlAttribute] = candidateUrl
                if (!isCurrentServer(candidateUrl)) {
                    attributes[OmitSessionAttribute] = Unit
                }
            }
            check(request.status == OK)
            replaceServerUrl(candidateUrl)
            ServerValidation.VALID
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            ServerValidation.INVALID
        }
    }
}

/** Sends a request to another server than the current one, without the session. */
internal fun HttpRequestBuilder.useServer(serverUrl: String?) {
    if (serverUrl == null) return
    val server = Url(serverUrl)
    url.host = server.host
    url.port = server.port
    attributes[ServerUrlAttribute] = serverUrl
    attributes[OmitSessionAttribute] = Unit
}

internal suspend fun HttpResponse.orThrow() {
    if (!status.isSuccess()) {
        throw call.attributes.takeOrNull(KEY_INTERNAL_ERROR)?.run(::AnyStreamClientException)
            ?: AnyStreamClientException(this, bodyAsText())
    }
}

internal suspend inline fun <reified T> HttpResponse.bodyOrThrow(): T {
    return if (status.isSuccess()) {
        when (T::class) {
            String::class -> bodyAsText() as T
            else -> body()
        }
    } else {
        throw call.attributes.takeOrNull(KEY_INTERNAL_ERROR)?.run(::AnyStreamClientException)
            ?: AnyStreamClientException(this, bodyAsText())
    }
}

fun HttpRequestBuilder.pageParam(page: Int) {
    parameter(PAGE, page)
}
