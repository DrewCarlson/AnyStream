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
package anystream.metadata.core

import anystream.commands.WorkerOutcome
import anystream.metadata.core.api.ProviderImageBytes
import anystream.metadata.core.api.ProviderImageSource
import anystream.models.api.MAX_IMAGE_BYTES
import io.ktor.client.HttpClient
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.utils.io.readBuffer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.io.readByteArray
import org.slf4j.LoggerFactory

private val logger = LoggerFactory.getLogger("anystream.metadata.core.FetchImage")

private val WEB_ADDRESS = Regex("https?://.+", RegexOption.IGNORE_CASE)

private val TEMPORARY_ERRORS = setOf(HttpStatusCode.RequestTimeout, HttpStatusCode.TooEarly, HttpStatusCode.TooManyRequests)

fun isWebAddress(address: String): Boolean = WEB_ADDRESS.matches(address)

/** Loads a picture from its web address. */
suspend fun HttpClient.fetchImage(source: ProviderImageSource): WorkerOutcome<ProviderImageBytes> {
    // Ktor would look for others on this computer. Plugins have them, also after they were turned off.
    if (!isWebAddress(source.remoteUrl)) return WorkerOutcome.Failure.ParserFailure("${source.remoteUrl} isn't a web address")
    return try {
        prepareGet(source.remoteUrl).execute { response ->
            if (response.status.isSuccess()) {
                val mime = response.contentType()?.toString() ?: "application/octet-stream"
                val bytes = response.bodyAsChannel().readBuffer(MAX_IMAGE_BYTES + 1L).readByteArray()
                if (bytes.size > MAX_IMAGE_BYTES) {
                    WorkerOutcome.Failure.ParserFailure("The image at ${source.remoteUrl} is too large")
                } else {
                    WorkerOutcome.Success(ProviderImageBytes(bytes = bytes, mimeType = mime))
                }
            } else {
                val error = "HTTP ${response.status.value} for ${source.remoteUrl}"
                if (response.status.value in 400..499 && response.status !in TEMPORARY_ERRORS) {
                    // The image doesn't exist, which another attempt doesn't change.
                    WorkerOutcome.Failure.ParserFailure(error)
                } else {
                    WorkerOutcome.Failure.IoFailure(cause = IllegalStateException(error))
                }
            }
        }
    } catch (e: Throwable) {
        currentCoroutineContext().ensureActive()
        logger.debug("Image fetch failed for {}", source.remoteUrl, e)
        WorkerOutcome.Failure.IoFailure(cause = e)
    }
}
