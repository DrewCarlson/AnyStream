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
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import org.slf4j.LoggerFactory

private val logger = LoggerFactory.getLogger("anystream.metadata.core.FetchImage")

private val WEB_ADDRESS = Regex("https?://.+", RegexOption.IGNORE_CASE)

fun isWebAddress(address: String): Boolean = WEB_ADDRESS.matches(address)

/** Loads a picture from its web address. */
suspend fun HttpClient.fetchImage(source: ProviderImageSource): WorkerOutcome<ProviderImageBytes> {
    // Ktor would look for others on this computer. Plugins have them, also after they were turned off.
    if (!isWebAddress(source.remoteUrl)) return WorkerOutcome.Failure.ParserFailure("${source.remoteUrl} is no web address")
    return try {
        val response = get(source.remoteUrl)
        if (response.status.isSuccess()) {
            val mime = response.contentType()?.toString() ?: "application/octet-stream"
            WorkerOutcome.Success(ProviderImageBytes(bytes = response.bodyAsBytes(), mimeType = mime))
        } else {
            WorkerOutcome.Failure.IoFailure(cause = IllegalStateException("HTTP ${response.status.value} for ${source.remoteUrl}"))
        }
    } catch (e: Throwable) {
        logger.debug("Image fetch failed for {}", source.remoteUrl, e)
        WorkerOutcome.Failure.IoFailure(cause = e)
    }
}
