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

import anystream.models.MetadataId
import coil3.Extras
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.annotation.ExperimentalCoilApi
import coil3.decode.BlackholeDecoder
import coil3.getExtra
import coil3.network.CacheStrategy
import coil3.network.CacheStrategy.ReadResult
import coil3.network.NetworkRequest
import coil3.network.NetworkResponse
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.Options
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** How long a stored picture is used without a question to the server. */
private val FreshAge = 10.minutes

/** The same for one that is missing. The server gets those of a new title a moment later. */
private val MissingAge = 15.seconds

/** How long it is shown while the server is asked in the background. */
private val ShownAge = 7.days

/** When the background can start, the pictures on the screen come first. */
private val CheckDelay = 2.seconds
private const val MAX_CHECKS = 2

/** For requests of [PictureChecks]. */
internal val IsCheck = Extras.Key(default = false)

/** Asks for pictures in the background, which are shown from the next time on. */
internal class PictureChecks(
    private val scope: CoroutineScope,
    private val loader: () -> ImageLoader,
    private val context: PlatformContext,
) {
    private val running = MutableStateFlow(emptySet<String>())
    private val permits = Semaphore(MAX_CHECKS)

    @OptIn(ExperimentalCoilApi::class)
    fun start(url: String) {
        if (url in running.getAndUpdate { it + url }) return
        scope.launch {
            try {
                delay(CheckDelay)
                val request = ImageRequest
                    .Builder(context)
                    .data(url)
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    // Only the file is needed.
                    .decoderFactory(BlackholeDecoder.Factory())
                    .apply { extras[IsCheck] = true }
                    .build()
                permits.withPermit { loader().execute(request) }
            } finally {
                running.update { it - url }
            }
        }
    }
}

/** The pictures that got new ones since the app started. */
internal class ChangedPictures(
    private val clock: Clock = Clock.System,
) {
    private val times = MutableStateFlow<Map<MetadataId, Long>>(emptyMap())

    fun add(id: MetadataId) = times.update { it + (id to clock.now().toEpochMilliseconds()) }

    /** @param url as from ImagesApiClient.buildImageUrl. */
    fun hasChangedSince(
        url: String,
        millis: Long,
    ): Boolean = times.value.any { (id, time) -> time >= millis && "/${id.value}/" in url }
}

/**
 * Asks the server whether a picture is still the one that was stored, because users can choose another one.
 * By default, the first picture of an address stays forever.
 */
@OptIn(ExperimentalCoilApi::class)
internal class RevalidatingCacheStrategy(
    private val clock: Clock = Clock.System,
    private val changed: ChangedPictures = ChangedPictures(clock),
    /** Gets the address of a picture that is shown although there can be a newer one. */
    private val onOutdated: (url: String) -> Unit,
) : CacheStrategy by CacheStrategy.DEFAULT {
    override suspend fun read(
        cacheResponse: NetworkResponse,
        networkRequest: NetworkRequest,
        options: Options,
    ): ReadResult {
        val age = clock.now().toEpochMilliseconds() - cacheResponse.responseMillis
        // The time is negative when the clock was changed.
        val url = networkRequest.url
        if (!changed.hasChangedSince(url, cacheResponse.responseMillis)) {
            // The code is that of the last answer, which can be that nothing has changed.
            val isPicture = cacheResponse.code == 200 || cacheResponse.code == 304
            val freshAge = if (isPicture) FreshAge else MissingAge
            if (age in 0..<freshAge.inWholeMilliseconds) return ReadResult(cacheResponse)
            if (isPicture && age in 0..<ShownAge.inWholeMilliseconds && !options.getExtra(IsCheck)) {
                onOutdated(url)
                return ReadResult(cacheResponse)
            }
        }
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
