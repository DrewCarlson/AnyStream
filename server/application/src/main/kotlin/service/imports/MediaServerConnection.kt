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
package anystream.service.imports

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.accept
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.isSuccess
import io.ktor.http.parseUrl
import io.ktor.http.takeFrom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.channels.UnresolvedAddressException
import java.security.GeneralSecurityException
import javax.net.ssl.SSLException
import kotlin.time.Duration.Companion.seconds

/** Everything that Plex and Jellyfin create, and nothing that could end a header. */
private val TOKEN = Regex("[A-Za-z0-9._~+/=-]{1,4096}")

private val remoteJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
}

/** Never follows redirects, which would send the token to another server. */
internal fun HttpClient.forImports(): HttpClient =
    config {
        followRedirects = false
        expectSuccess = false
        install(HttpTimeout) {
            connectTimeoutMillis = 10.seconds.inWholeMilliseconds
            socketTimeoutMillis = 60.seconds.inWholeMilliseconds
            requestTimeoutMillis = 120.seconds.inWholeMilliseconds
        }
    }

/**
 * Sends requests to the server at an [address] that an administrator entered, and to no other one.
 *
 * @param http see [forImports].
 * @param credentials the headers with the token, sent with every request.
 */
internal class MediaServerConnection(
    private val http: HttpClient,
    address: String,
    private val credentials: Map<String, String>,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val address = parseAddress(address)

    suspend fun <T> get(
        path: String,
        answer: DeserializationStrategy<T>,
        parameters: Map<String, Any> = emptyMap(),
        extraHeaders: Map<String, String> = emptyMap(),
    ): T {
        val text = request(path) {
            val response = http.get(address + path) {
                accept(ContentType.Application.Json)
                (credentials + extraHeaders).forEach { (name, value) -> header(name, value) }
                parameters.forEach { (name, value) -> parameter(name, value) }
            }
            response.requireSuccess()
            response.bodyAsText()
        }
        return try {
            remoteJson.decodeFromString(answer, text)
        } catch (e: SerializationException) {
            logger.debug("Unexpected answer to {}", path, e)
            throw ImportException("The server sent an unexpected response. Check the address and the server type.")
        }
    }

    private suspend fun <T> request(
        path: String,
        block: suspend () -> T,
    ): T =
        try {
            block()
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            // Only the request was cancelled, as it took too long.
            throw ImportException("The server took too long to respond. Try again later.")
        } catch (e: SSLException) {
            throw insecure(path, e)
        } catch (e: GeneralSecurityException) {
            throw insecure(path, e)
        } catch (e: IOException) {
            throw unreachable(path, e)
        } catch (e: UnresolvedAddressException) {
            throw unreachable(path, e)
        } catch (e: IllegalArgumentException) {
            // With https://, for an answer that isn't encrypted.
            throw wrongProtocol(path, e)
        }

    private fun insecure(
        path: String,
        cause: Exception,
    ): ImportException {
        logger.warn("No secure connection for {}", path, cause)
        return ImportException("Couldn't connect securely. The server's certificate must be valid for this address.")
    }

    private fun wrongProtocol(
        path: String,
        cause: Exception,
    ): ImportException {
        logger.warn("No usable connection for {}", path, cause)
        return ImportException("Couldn't connect to the server. Check whether its address starts with http:// or https://.")
    }

    private fun unreachable(
        path: String,
        cause: Exception,
    ): ImportException {
        logger.warn("No answer to {}", path, cause)
        return ImportException("Couldn't reach the server. Check the address and that the server is running.")
    }

    private fun HttpResponse.requireSuccess() {
        if (status.isSuccess()) return
        val message = when (status) {
            HttpStatusCode.Unauthorized, HttpStatusCode.Forbidden -> {
                "The server rejected the token. Use the owner's token for Plex, or an API key for Jellyfin."
            }

            HttpStatusCode.ServiceUnavailable -> {
                "The server isn't ready yet. Try again later."
            }

            else -> {
                if (status.value in 300..399) {
                    "The server redirects to ${findRedirect()}. Enter the final address instead."
                } else {
                    "The server returned an error (${status.value}). Check the address."
                }
            }
        }
        throw ImportException(message, status.value)
    }

    private fun HttpResponse.findRedirect(): String {
        val target = headers[HttpHeaders.Location]?.let { runCatching { URLBuilder(address).takeFrom(it).build() }.getOrNull() }
            ?: return "another address"
        val port = if (target.specifiedPort == 0) "" else ":${target.specifiedPort}"
        return "${target.protocol.name}://${target.host}$port"
    }
}

/** @return the address without a slash at the end. */
internal fun parseAddress(
    address: String,
    example: String = "http://192.168.1.10:32400",
): String {
    val text = address.trim().trimEnd('/').let { if ("://" in it) it else "http://$it" }
    val url: Url? = parseUrl(text)
    val isUsable = url != null &&
        url.protocol.name in setOf("http", "https") &&
        text.substringAfter("://").isNotEmpty() &&
        url.host.isNotEmpty() &&
        url.user == null &&
        url.password == null &&
        text.none { it == '?' || it == '#' || it.isWhitespace() }
    if (!isUsable) throw ImportException("Enter a server address like $example.")
    return text
}

internal fun parseToken(token: String): String =
    token.trim().takeIf(TOKEN::matches) ?: throw ImportException("Enter only the token, without quotes or spaces.")
