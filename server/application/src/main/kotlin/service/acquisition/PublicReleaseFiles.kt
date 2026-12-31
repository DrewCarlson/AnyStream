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
package anystream.service.acquisition

import anystream.acquisition.provider.DownloadSource
import anystream.acquisition.provider.ReleaseFileLoader
import anystream.acquisition.provider.ReleaseFileRequest
import anystream.acquisition.provider.ReleaseProviderException
import anystream.acquisition.provider.ReleaseProviderProblem
import anystream.acquisition.provider.countSiteRequest
import anystream.models.api.MAX_DOWNLOAD_FILE_BYTES
import anystream.util.MagnetRedirectException
import anystream.util.NotPublicException
import anystream.util.OtherWebsiteException
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.fromHttpToGmtDate
import io.ktor.utils.io.readBuffer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.io.readByteArray
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** After an error of the server, as the only one that is often gone at once. */
private const val MORE_ATTEMPTS = 2
private const val ERROR_BYTES = 4096
private const val MAX_CAUSES = 10
private val SUCCESS = 200..299

/** Also the ones that sites for Usenet send for a limit. */
private val SERVER_ERRORS = 500..599
private val LOGIN_ERRORS = 100..199
private const val NO_SUCH_RELEASE = 300

/** What sites for Usenet send instead of the file, with a status of 200. */
private val SITE_ERROR = Regex("""<error\b[^>]*\bcode\s*=\s*["'](\d{1,4})["'][^>]*>""", RegexOption.IGNORE_CASE)
private val LIMIT_TEXT = Regex("""\blimit\b""", RegexOption.IGNORE_CASE)

/** Only loads from public addresses, a site could name any other. */
class PublicReleaseFiles(
    private val reader: DownloadSourceReader,
    private val pauseBetweenAttempts: Duration = 2.seconds,
) : ReleaseFileLoader {
    private val logger = LoggerFactory.getLogger(this::class.java)

    override suspend fun load(request: ReleaseFileRequest): DownloadSource {
        if (!isWebAddress(request.address)) throw failure(ReleaseProviderProblem.UNEXPECTED_ANSWER)
        return try {
            read(request)
        } catch (e: MagnetRedirectException) {
            readMagnetLink(e.link) ?: throw failure(ReleaseProviderProblem.UNEXPECTED_ANSWER)
        } catch (e: ReleaseProviderException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            // The address, which can have a key of the user, is part of some messages.
            logger.info("Couldn't load the file of a release: {}", e::class.simpleName)
            // Waiting doesn't help when the site names an address in the own network, or another website for a form.
            val isRefused = generateSequence<Throwable>(e) { it.cause }
                .take(MAX_CAUSES)
                .any { it is NotPublicException || it is OtherWebsiteException }
            throw failure(if (isRefused) ReleaseProviderProblem.UNEXPECTED_ANSWER else ReleaseProviderProblem.UNREACHABLE)
        }
    }

    private suspend fun read(request: ReleaseFileRequest): DownloadSource {
        repeat(MORE_ATTEMPTS) {
            countSiteRequest(isFile = true)
            val attempt = reader.get(request.address, request.method, request.headers) {
                Attempt(it.takeUnless(HttpResponse::canChangeSoon)?.readSource())
            }
            attempt.source?.let { return it }
            delay(maxOf(pauseBetweenAttempts, request.pause))
        }
        countSiteRequest(isFile = true)
        return reader.get(request.address, request.method, request.headers) { it.readSource() }
    }
}

private class Attempt(
    /** Null to try it again. */
    val source: DownloadSource?,
)

private fun HttpResponse.canChangeSoon(): Boolean = status.value in SERVER_ERRORS && headers[HttpHeaders.RetryAfter] == null

private suspend fun HttpResponse.readSource(): DownloadSource {
    findProblem(status.value)?.let { throw failure(it, findRetryAfter()) }
    val content = bodyAsChannel().readBuffer(MAX_DOWNLOAD_FILE_BYTES + 1L).readByteArray()
    if (content.size > MAX_DOWNLOAD_FILE_BYTES) throw failure(ReleaseProviderProblem.UNEXPECTED_ANSWER)
    return readFile(content) ?: throw failure(findProblem(content))
}

/** Null when the answer has a file. */
private fun findProblem(status: Int): ReleaseProviderProblem? =
    when (status) {
        in SUCCESS -> null
        401 -> ReleaseProviderProblem.LOGIN_REFUSED
        403, 451 -> ReleaseProviderProblem.BLOCKED
        404, 410 -> ReleaseProviderProblem.NOT_FOUND
        429 -> ReleaseProviderProblem.LIMIT_REACHED
        in SERVER_ERRORS -> ReleaseProviderProblem.UNREACHABLE
        else -> ReleaseProviderProblem.UNEXPECTED_ANSWER
    }

private fun findProblem(content: ByteArray): ReleaseProviderProblem {
    val error = SITE_ERROR.find(content.copyOf(minOf(content.size, ERROR_BYTES)).decodeToString())
    val code = error?.groupValues?.get(1)?.toInt() ?: return ReleaseProviderProblem.UNEXPECTED_ANSWER
    return when {
        code == 429 || code in SERVER_ERRORS || LIMIT_TEXT.containsMatchIn(error.value) -> ReleaseProviderProblem.LIMIT_REACHED
        code in LOGIN_ERRORS -> ReleaseProviderProblem.LOGIN_REFUSED
        code == NO_SUCH_RELEASE -> ReleaseProviderProblem.NOT_FOUND
        else -> ReleaseProviderProblem.UNEXPECTED_ANSWER
    }
}

/** Either seconds or a date. */
private fun HttpResponse.findRetryAfter(): Long? {
    val value = headers[HttpHeaders.RetryAfter]?.trim() ?: return null
    val seconds = value.toLongOrNull()
        ?: runCatching { value.fromHttpToGmtDate().timestamp / 1000 - Clock.System.now().epochSeconds }.getOrNull()
    return seconds?.coerceAtLeast(0)
}

private fun failure(
    problem: ReleaseProviderProblem,
    retryAfterSeconds: Long? = null,
) = ReleaseProviderException(problem, "The file of the release couldn't be loaded", retryAfterSeconds)
