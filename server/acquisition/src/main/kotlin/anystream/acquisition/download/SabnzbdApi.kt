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
package anystream.acquisition.download

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.client.request.parameter
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlin.time.Duration.Companion.seconds

private val TIMEOUT = 25.seconds
private val CONNECT_TIMEOUT = 10.seconds
private const val MAX_PLAIN_ERROR_LENGTH = 300

/**
 * Asks SABnzbd.
 *
 * It wants its key in the address, and errors of the HTTP client have that address. So no exception from here has
 * another one as its cause, and their messages are made here.
 */
internal class SabnzbdApi(
    engine: HttpClientEngine,
    private val url: String,
    private val key: String?,
) : AutoCloseable {
    private val http = HttpClient(engine) {
        // The key must not get to another server.
        followRedirects = false
        expectSuccess = false
        install(HttpTimeout) {
            requestTimeoutMillis = TIMEOUT.inWholeMilliseconds
            connectTimeoutMillis = CONNECT_TIMEOUT.inWholeMilliseconds
        }
    }

    override fun close() = http.close()

    suspend fun get(
        mode: String,
        vararg parameters: Pair<String, String>,
    ): JsonObject = ask(HttpMethod.Get, listOf("mode" to mode) + parameters)

    suspend fun upload(
        content: ByteArray,
        fileName: String,
        parameters: List<Pair<String, String>>,
    ): JsonObject {
        val form = formData {
            append("mode", "addfile")
            parameters.forEach { (name, value) -> append(name, value) }
            append(
                "name",
                content,
                Headers.build {
                    append(HttpHeaders.ContentType, "application/x-nzb")
                    append(HttpHeaders.ContentDisposition, "filename=\"$fileName\"")
                },
            )
        }
        return ask(HttpMethod.Post, emptyList(), MultiPartFormDataContent(form))
    }

    private suspend fun ask(
        method: HttpMethod,
        parameters: List<Pair<String, String>>,
        form: MultiPartFormDataContent? = null,
    ): JsonObject {
        val (status, text) = try {
            val response = http.request("$url/api") {
                this.method = method
                parameters.forEach { (name, value) -> parameter(name, value) }
                parameter("output", "json")
                key?.let { parameter("apikey", it) }
                form?.let(::setBody)
            }
            response.status to response.bodyAsText()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            val detail = "(${e.javaClass.simpleName})"
            throw if (e.isConnectionError() || e is CancellationException) {
                DownloadClientException(DownloadClientProblem.UNREACHABLE, "SABnzbd can't be reached $detail")
            } else {
                DownloadClientException(DownloadClientProblem.UNEXPECTED_ANSWER, "SABnzbd sent an unexpected answer $detail")
            }
        }
        val answer = parse(text)
        val error = if (answer != null) answer.text("error") else text.takeIf { it.length < MAX_PLAIN_ERROR_LENGTH }
        when {
            error != null && error.contains("API Key", ignoreCase = true) -> {
                throw DownloadClientException(DownloadClientProblem.LOGIN_REFUSED, "SABnzbd refused the API key")
            }

            // Only without a user name in its settings, it has a list of the names that it can be reached by.
            status == HttpStatusCode.Forbidden && error?.contains("hostname", ignoreCase = true) == true -> {
                throw DownloadClientException(
                    DownloadClientProblem.LOGIN_REFUSED,
                    "SABnzbd doesn't accept the host name in its address, it has to be added to host_whitelist",
                )
            }

            // Its settings can limit the networks that may connect.
            status == HttpStatusCode.Forbidden || status == HttpStatusCode.Unauthorized -> {
                throw DownloadClientException(DownloadClientProblem.LOGIN_REFUSED, "SABnzbd refused the access of the server")
            }

            status.value in 502..504 -> {
                throw DownloadClientException(DownloadClientProblem.UNREACHABLE, "SABnzbd can't be reached (${status.value})")
            }

            error != null && answer != null -> {
                throw DownloadClientException(DownloadClientProblem.REFUSED, "SABnzbd refused the request: ${cleanClientText(error, key)}")
            }

            answer == null || status != HttpStatusCode.OK -> {
                throw DownloadClientException(
                    DownloadClientProblem.UNEXPECTED_ANSWER,
                    "SABnzbd sent an unexpected answer (${status.value})",
                )
            }
        }
        return answer
    }

    private fun parse(text: String): JsonObject? =
        try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (_: SerializationException) {
            null
        }
}

/*
 * SABnzbd writes numbers and flags as either text or numbers, which also differs between its versions.
 */

internal fun JsonObject.child(name: String): JsonObject? = get(name) as? JsonObject

internal fun JsonObject.children(name: String): List<JsonObject> = (get(name) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

internal fun JsonObject.text(name: String): String? = get(name).toText()

/** Also when it's a single text with commas. */
internal fun JsonObject.texts(name: String): List<String> =
    when (val value = get(name)) {
        is JsonArray -> {
            value.mapNotNull { it.toText() }
        }

        else -> {
            value
                .toText()
                ?.split(',')
                ?.map(String::trim)
                .orEmpty()
        }
    }.filter(String::isNotEmpty)

internal fun JsonObject.number(name: String): Double? = text(name)?.trim()?.toDoubleOrNull()?.takeIf(Double::isFinite)

internal fun JsonObject.flag(name: String): Boolean? {
    val value = get(name) as? JsonPrimitive ?: return null
    return value.booleanOrNull ?: when (value.contentOrNull?.lowercase()) {
        "1", "true" -> true
        "0", "false", "" -> false
        else -> null
    }
}

private fun JsonElement?.toText(): String? = (this as? JsonPrimitive)?.contentOrNull
