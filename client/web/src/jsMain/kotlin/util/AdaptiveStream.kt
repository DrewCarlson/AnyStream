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
package anystream.util

import anystream.libs.VjsPlayer
import js.objects.unsafeJso

/** Until something was measured, enough for 720p. */
private const val INITIAL_BANDWIDTH = 5_000_000.0

/** The room that video.js leaves when it chooses a quality. */
private const val BANDWIDTH_VARIANCE = 1.2

/**
 * How long the server may take for the first part in another quality. Longer means that it converts too slowly,
 * which a lower quality helps with as well.
 */
private const val MAX_CONVERSION_START_MS = 4_000.0

private const val HEADERS_RECEIVED = 2

/** Kept for the next player, null when the browser plays HLS itself. */
private var lastBandwidth: Double? = null

/** What a stream should need at most, so that video.js starts with the same quality as the server. */
fun findStreamBandwidth(): Int = ((lastBandwidth ?: INITIAL_BANDWIDTH) / BANDWIDTH_VARIANCE).coerceAtMost(Int.MAX_VALUE.toDouble()).toInt()

/** The options of video.js for streams that contain several qualities. */
fun adaptiveStreamOptions(): dynamic =
    unsafeJso<dynamic> {
        vhs = unsafeJso<dynamic> {
            bandwidth = lastBandwidth ?: INITIAL_BANDWIDTH
            // Of the browser, for all sites. It would replace what is measured here.
            useNetworkInformationApi = false
            // The server would have to start again with every change of the window.
            limitRenditionByPlayerDimensions = false
        }
    }

/** Has to be called before a source is set. */
fun VjsPlayer.measureBandwidth() {
    on("xhr-hooks-ready") {
        asDynamic().tech(true)?.vhs?.xhr?.onRequest { options: dynamic ->
            val beforeSend = options.beforeSend
            options.beforeSend = { request: dynamic ->
                request.addEventListener("readystatechange", { ignoreConversionTime(request) })
                if (beforeSend != null) beforeSend.call(options, request)
            }
            options
        }
    }
}

/** Waiting for the encoder says nothing about the connection, but video.js would count it. */
internal fun ignoreConversionTime(
    request: dynamic,
    now: Double = kotlin.js.Date.now(),
) {
    if (request.readyState != HEADERS_RECEIVED) return
    val waited = now - request.requestTime.unsafeCast<Double>()
    // Not zero, which would make the bandwidth infinite.
    if (waited in 1.0..MAX_CONVERSION_START_MS) request.requestTime = now - 1
}

/** Has to be called before the player is gone. */
fun VjsPlayer.rememberBandwidth() {
    val measured = asDynamic().tech(true)?.vhs?.bandwidth
    if (jsTypeOf(measured) == "number" && measured > 0) lastBandwidth = measured.unsafeCast<Double>()
}
