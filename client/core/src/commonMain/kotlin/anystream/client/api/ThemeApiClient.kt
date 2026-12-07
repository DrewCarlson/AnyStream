/*
 * AnyStream
 * Copyright (C) 2022 AnyStream Maintainers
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

import anystream.models.MetadataId
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** The music for the page of a movie or show. */
class ThemeMusic(
    val data: ByteArray,
    val contentType: String?,
)

class ThemeApiClient(
    private val core: AnyStreamApiCore,
) {
    /** Null when the movie or show has none, or it can't be loaded, as with older servers. */
    suspend fun getTheme(titleId: MetadataId): ThemeMusic? =
        try {
            val response = core.http.get("/api/media/${titleId.value}/theme")
            if (response.status.isSuccess()) {
                ThemeMusic(response.bodyAsBytes(), response.headers[HttpHeaders.ContentType]).takeIf { it.data.isNotEmpty() }
            } else {
                null
            }
        } catch (_: Throwable) {
            // Browsers don't report failed requests as an Exception.
            currentCoroutineContext().ensureActive()
            null
        }
}
