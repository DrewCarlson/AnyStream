/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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

import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.plugins.*
import io.ktor.server.request.*
import io.ktor.util.*
import io.ktor.utils.io.*

private val OWN_LIMIT = AttributeKey<Long>("BodyLimit")

/** For the few requests that need another limit than the others. Has to be set before the body is received. */
fun ApplicationCall.limitBody(maxBytes: Long) = attributes.put(OWN_LIMIT, maxBytes)

/**
 * Refuses requests with more than [defaultMaxBytes], also those that don't tell their size.
 *
 * The plugin of Ktor also copies the messages of web sockets in some engines, which then arrive too late.
 */
fun Application.limitBodies(defaultMaxBytes: Long) {
    receivePipeline.intercept(ApplicationReceivePipeline.Before) { body ->
        val isWebSocket = call.request.httpMethod == HttpMethod.Get && call.request.header(HttpHeaders.Upgrade) != null
        if (body !is ByteReadChannel || isWebSocket) return@intercept
        val maxBytes = call.attributes.getOrNull(OWN_LIMIT) ?: defaultMaxBytes
        if ((call.request.contentLength() ?: 0) > maxBytes) throw PayloadTooLargeException(maxBytes)
        val limited = call.writer {
            body.copyTo(channel, maxBytes)
            if (!body.exhausted()) throw PayloadTooLargeException(maxBytes)
        }
        proceedWith(limited.channel)
    }
}
