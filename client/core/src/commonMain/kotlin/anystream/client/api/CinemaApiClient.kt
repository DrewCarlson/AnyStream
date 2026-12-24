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
package anystream.client.api

import anystream.models.MediaLinkId
import anystream.models.api.CinemaMode
import anystream.models.api.CinemaProgram
import anystream.models.api.CinemaVideo
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

/** The movie doesn't wait longer for what could play before it. */
private val PROGRAM_TIMEOUT = 3.seconds

/** Trailers and more before a movie. */
class CinemaApiClient(
    private val core: AnyStreamApiCore,
) {
    /** Fails on older servers. */
    suspend fun getMode(): CinemaMode = core.http.get("/api/cinema").bodyOrThrow()

    suspend fun updateMode(mode: CinemaMode): CinemaMode =
        core.http
            .put("/api/cinema") {
                contentType(ContentType.Application.Json)
                setBody(mode)
            }.bodyOrThrow()

    /**
     * What to play before a file, in this order. Nothing unless a movie starts from the beginning, and when it can't be
     * loaded.
     *
     * @param startsOver whether the last position isn't used.
     */
    suspend fun findVideos(
        mediaLinkId: MediaLinkId,
        startsOver: Boolean = false,
    ): List<CinemaVideo> =
        try {
            withTimeoutOrNull(PROGRAM_TIMEOUT) {
                core.http
                    .get("/api/cinema/program/${mediaLinkId.value}") { if (startsOver) parameter("startsOver", true) }
                    .bodyOrThrow<CinemaProgram>()
                    .videos
            }.orEmpty()
        } catch (_: Throwable) {
            // Browsers don't report failed requests as an Exception.
            currentCoroutineContext().ensureActive()
            emptyList()
        }
}
