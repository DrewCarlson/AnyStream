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
package anystream.util

import anystream.json
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.content.EntityTagVersion
import io.ktor.http.content.TextContent
import io.ktor.http.content.versions
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.RoutingContext
import java.security.MessageDigest

/** Answers with [value], or only that it is still the same when the client says so with If-None-Match. */
suspend inline fun <reified T : Any> RoutingContext.respondTagged(value: T) = respondTaggedJson(json.encodeToString(value))

/** Only apps keep the answer, they know whose it is. A browser would keep it for all users who sign in with it. */
suspend fun RoutingContext.respondTaggedJson(text: String) {
    val hash = MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).toHexString()
    call.response.header(HttpHeaders.CacheControl, "private, no-store")
    call.respond(TextContent(text, ContentType.Application.Json).apply { versions = listOf(EntityTagVersion(hash, weak = false)) })
}
