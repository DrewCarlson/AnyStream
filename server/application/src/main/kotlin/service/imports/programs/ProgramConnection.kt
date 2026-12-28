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
package anystream.service.imports.programs

import anystream.models.ImportProgram
import anystream.service.imports.ImportException
import anystream.service.imports.forImports
import anystream.service.imports.parseAddress
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.accept
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.isSuccess
import io.ktor.utils.io.jvm.javaio.toInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.decodeToSequence
import org.slf4j.LoggerFactory
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.channels.UnresolvedAddressException
import java.security.GeneralSecurityException
import javax.net.ssl.SSLException
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Short ones could be anything, and are removed from all logs. */
private val KEY = Regex("[\\x21-\\x7E]{20,200}")

private const val MAX_BYTES = 200_000_000L

private val programJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
}

/** Everything that is read from other programs. Nothing is ever sent to them but these requests. */
internal enum class ProgramPath(
    val path: String,
) {
    STATUS("/api/v3/system/status"),
    MOVIES("/api/v3/movie"),
    FILES("/api/v3/moviefile"),
    SHOWS("/api/v3/series"),
    EPISODES("/api/v3/episode"),
    EPISODE_FILES("/api/v3/episodefile"),
    PROFILES("/api/v3/qualityprofile"),
    RELEASE_PROFILES("/api/v3/releaseprofile"),
    DELAYS("/api/v3/delayprofile"),
    NAMES("/api/v3/config/naming"),
    FOLDERS("/api/v3/rootfolder"),
    CLIENTS("/api/v3/downloadclient"),
    SITES("/api/v3/indexer"),
    BLOCKED("/api/v3/blocklist"),
    HISTORY("/api/v3/history"),
    QUEUE("/api/v3/queue/status"),
    PROWLARR_STATUS("/api/v1/system/status"),
    PROWLARR_SITES("/api/v1/indexer"),
    APP_PROFILES("/api/v1/appprofile"),
}

private const val PING = "/ping"

/**
 * Reads from the program at the [address] that an administrator entered, and from no other one.
 *
 * @param http see [forImports].
 */
internal class ProgramConnection(
    private val http: HttpClient,
    private val program: ImportProgram,
    private val address: String,
    private val key: String,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val name = program.label

    /** @throws ImportException */
    @OptIn(ExperimentalSerializationApi::class)
    suspend fun <T> get(
        path: ProgramPath,
        answer: DeserializationStrategy<T>,
        parameters: Map<String, Any> = emptyMap(),
    ): T = read(path, parameters) { programJson.decodeFromStream(answer, it) }

    /**
     * Reads a list without ever having all of its text in memory.
     *
     * @throws ImportException
     */
    @OptIn(ExperimentalSerializationApi::class)
    suspend fun <T> getList(
        path: ProgramPath,
        element: DeserializationStrategy<T>,
        limit: Int = 10_000,
        parameters: Map<String, Any> = emptyMap(),
    ): List<T> {
        val context = currentCoroutineContext()
        return read(path, parameters) { stream ->
            buildList {
                for (item in programJson.decodeToSequence(stream, element, DecodeSequenceMode.ARRAY_WRAPPED)) {
                    context.ensureActive()
                    if (size == limit) throw ImportException("$name has more entries than AnyStream can import.")
                    add(item)
                }
            }
        }
    }

    private suspend fun <T> read(
        path: ProgramPath,
        parameters: Map<String, Any>,
        decode: (InputStream) -> T,
    ): T =
        try {
            http
                .prepareGet(address + path.path) {
                    accept(ContentType.Application.Json)
                    header("X-Api-Key", key)
                    for ((name, value) in parameters) {
                        if (value is Iterable<*>) value.forEach { parameter(name, it) } else parameter(name, value)
                    }
                    timeout { requestTimeoutMillis = 10.minutes.inWholeMilliseconds }
                }.execute { response ->
                    response.requireSuccess(path)
                    val stream = LimitedStream(response.bodyAsChannel().toInputStream()) {
                        throw ImportException("$name sent more data than AnyStream can import.")
                    }
                    withContext(Dispatchers.IO) {
                        try {
                            decode(stream)
                        } catch (e: IllegalArgumentException) {
                            // Also dates that can't be read.
                            throw if (stream.isIncomplete()) incomplete(path) else unexpected(path, e)
                        } catch (e: StackOverflowError) {
                            throw unexpected(path, e)
                        }
                    }
                }
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            throw ImportException("$name took too long to respond. Try again later.")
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

    private fun unexpected(
        path: ProgramPath,
        cause: Throwable,
    ): ImportException {
        // Its text has a part of the answer, which can be secret.
        logger.warn("Unexpected answer to {}: {}", path.path, cause::class.simpleName)
        val isStatus = path == ProgramPath.STATUS || path == ProgramPath.PROWLARR_STATUS
        return ImportException(
            if (isStatus) "Something else than $name is at this address." else "This version of $name isn't supported yet.",
        )
    }

    private fun incomplete(path: ProgramPath): ImportException {
        logger.warn("Incomplete answer to {}", path.path)
        return ImportException("The answer of $name was incomplete. Try again.")
    }

    private fun insecure(
        path: ProgramPath,
        cause: Exception,
    ): ImportException {
        logger.warn("No secure connection for {}", path.path, cause)
        return ImportException("Couldn't connect securely. The certificate of $name must be valid for this address.")
    }

    private fun wrongProtocol(
        path: ProgramPath,
        cause: Exception,
    ): ImportException {
        logger.warn("No usable connection for {}", path.path, cause)
        return ImportException("Couldn't connect to $name. Check whether its address starts with http:// or https://.")
    }

    private fun unreachable(
        path: ProgramPath,
        cause: Exception,
    ): ImportException {
        logger.warn("No answer to {}", path.path, cause)
        return ImportException("Couldn't reach $name. Check the address and that it is running.")
    }

    private fun HttpResponse.requireSuccess(path: ProgramPath) {
        if (status.isSuccess()) return
        val message = when {
            status == HttpStatusCode.Unauthorized || status == HttpStatusCode.Forbidden -> {
                "$name rejected the API key. You find it in $name under Settings > General."
            }

            // A later version may no longer have this interface.
            status == HttpStatusCode.NotFound && program == ImportProgram.SONARR && path == ProgramPath.STATUS -> {
                "Couldn't find $name at this address, or its version isn't supported yet. When it has a URL base, add it to the address."
            }

            status == HttpStatusCode.NotFound -> {
                "Couldn't find $name at this address. When it has a URL base, the address needs it as well."
            }

            status.value in 300..399 -> {
                "$name redirects to another address. Enter the final one, also with https:// and the URL base when it has them."
            }

            else -> {
                "$name returned an error (${status.value}). Try again later."
            }
        }
        throw ImportException(message, status.value)
    }
}

private class LimitedStream(
    stream: InputStream,
    private val onLimit: () -> Nothing,
) : FilterInputStream(stream) {
    private var count = 0L
    private var first = ' '
    private var last = ' '

    /** Whether a list or object has no end, as the connection was lost. Reads everything that is left. */
    fun isIncomplete(): Boolean {
        val rest = ByteArray(DEFAULT_BUFFER_SIZE)
        try {
            while (read(rest, 0, rest.size) >= 0) Unit
        } catch (_: IOException) {
            return true
        }
        return (first == '[' && last != ']') || (first == '{' && last != '}')
    }

    override fun read(): Int = super.read().also { if (it >= 0) add(byteArrayOf(it.toByte()), 0, 1) }

    override fun read(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ): Int = super.read(bytes, offset, length).also { if (it > 0) add(bytes, offset, it) }

    private fun add(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ) {
        for (index in offset until offset + length) {
            val character = bytes[index].toInt().toChar()
            if (character.isWhitespace()) continue
            if (first == ' ') first = character
            last = character
        }
        count += length
        if (count > MAX_BYTES) onLimit()
    }
}

/** For [ProgramConnection]. */
internal fun HttpClient.forPrograms(): HttpClient = forImports()

/** Whether anything is at the address, whatever it says. The key isn't needed for that. */
internal suspend fun HttpClient.isAnswering(address: String): Boolean =
    try {
        prepareGet(address + PING) {
            timeout {
                connectTimeoutMillis = 5.seconds.inWholeMilliseconds
                requestTimeoutMillis = 10.seconds.inWholeMilliseconds
            }
        }.execute { true }
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        false
    }

/** The same program always gets the same address, as it's found again by it. */
internal fun parseProgramAddress(
    address: String,
    program: ImportProgram,
): String {
    val port = when (program) {
        ImportProgram.RADARR -> 7878
        ImportProgram.PROWLARR -> 9696
        ImportProgram.SONARR -> 8989
    }
    val url = Url(parseAddress(address, example = "http://192.168.1.10:$port"))
    val shownPort = if (url.specifiedPort == 0 || url.specifiedPort == url.protocol.defaultPort) "" else ":${url.specifiedPort}"
    return "${url.protocol.name}://${url.host.lowercase()}$shownPort${url.encodedPath.trimEnd('/')}"
}

internal fun parseKey(key: String): String =
    key.trim().takeIf(KEY::matches) ?: throw ImportException("Enter only the API key, without quotes or spaces.")
