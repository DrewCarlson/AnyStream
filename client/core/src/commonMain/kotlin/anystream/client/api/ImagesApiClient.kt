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

import anystream.models.IdBase
import io.ktor.client.request.get
import io.ktor.client.statement.readRawBytes
import kotlinx.coroutines.flow.Flow

class ImagesApiClient(
    private val core: AnyStreamApiCore,
) {
    fun buildImageUrl(
        imageType: String,
        id: IdBase,
        width: Int = 0,
    ): String {
        return "${core.serverUrl}/api/image/${id.value}/$imageType.jpg?width=$width"
    }

    suspend fun load(
        imageType: String,
        id: IdBase,
        width: Int = 0,
    ): ByteArray {
        val response = core.http.get(buildImageUrl(imageType, id, width))
        response.orThrow()
        return response.readRawBytes()
    }

    /** The headers to load an image with, since not every user can see it. Only the server gets the session. */
    fun headersFor(url: String): Map<String, String> {
        val token = core.sessionManager.fetchToken()?.takeIf { url.startsWith("${core.serverUrl}/api/image/") }
        return if (token == null) emptyMap() else mapOf(AnyStreamApiCore.SESSION_KEY to token)
    }

    /** For browsers, which can't load images with a header. */
    val sessionToken: Flow<String?> get() = core.sessionManager.tokenFlow
}
