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
package anystream.service.imports

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf

/** Answers requests by their path, and with 404 when [answer] is null. */
internal class FakeMediaServer(
    private val answer: (HttpRequestData) -> String?,
) {
    val requests = mutableListOf<HttpRequestData>()
    var status = HttpStatusCode.OK
    var location: String? = null

    private val http = HttpClient(
        MockEngine { request ->
            requests += request
            val body = answer(request)
            val headers = location?.let { headersOf(HttpHeaders.Location, it) }
            respond(
                content = body.orEmpty(),
                status = if (body == null) HttpStatusCode.NotFound else status,
                headers = headers ?: headersOf(HttpHeaders.ContentType, "application/json"),
            )
        },
    )

    fun connect(address: String = "http://remote.test:1234/base/") =
        MediaServerConnection(http.forImports(), address, mapOf("X-Token" to "secret"))
}
