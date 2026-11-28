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
package anystream.ui.util

import coil3.network.CacheStrategy
import coil3.network.CacheStrategy.ReadResult
import coil3.network.NetworkRequest
import coil3.network.NetworkResponse
import coil3.request.Options
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

/** How long a stored picture is shown without a question to the server. */
private val MaxAge = 10.minutes

/**
 * Asks the server whether a picture is still the one that was stored, because users can choose another one.
 * By default, the first picture of an address stays forever.
 */
internal class RevalidatingCacheStrategy(
    private val clock: Clock = Clock.System,
) : CacheStrategy by CacheStrategy.DEFAULT {
    override suspend fun read(
        cacheResponse: NetworkResponse,
        networkRequest: NetworkRequest,
        options: Options,
    ): ReadResult {
        val age = clock.now().toEpochMilliseconds() - cacheResponse.responseMillis
        // The time is negative when the clock was changed.
        if (age in 0..<MaxAge.inWholeMilliseconds) return ReadResult(cacheResponse)
        val headers = networkRequest.headers.newBuilder()
        val etag = cacheResponse.headers["ETag"]
        val changedAt = cacheResponse.headers["Last-Modified"]
        if (etag != null) {
            headers["If-None-Match"] = etag
        } else if (changedAt != null) {
            headers["If-Modified-Since"] = changedAt
        }
        return ReadResult(networkRequest.copy(headers = headers.build()))
    }
}
