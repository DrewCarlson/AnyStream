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
package anystream.service.stats

import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.hooks.ResponseBodyReadyForSend
import io.ktor.server.request.contentLength

class TrafficMeterConfig {
    var meter: ServerTrafficMeter? = null
}

/**
 * Ktor plugin that feeds [ServerTrafficMeter] with request and response byte counts
 * drawn from `Content-Length`. Chunked/streamed bodies with no declared length are
 * skipped, they'll undercount but won't misreport.
 */
val TrafficMeter = createApplicationPlugin("TrafficMeter", ::TrafficMeterConfig) {
    val meter = requireNotNull(pluginConfig.meter) {
        "TrafficMeter plugin requires a ServerTrafficMeter instance"
    }

    onCall { call ->
        call.request.contentLength()?.let(meter::addReceived)
    }

    on(ResponseBodyReadyForSend) { _, content ->
        content.contentLength?.let(meter::addSent)
    }
}
