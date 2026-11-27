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

import anystream.client.SessionDataStore
import anystream.client.SessionManager
import anystream.client.json
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import io.ktor.utils.io.ByteReadChannel
import java.util.concurrent.ConcurrentHashMap

/**
 * Build an [AnyStreamApiCore] backed by a [MockEngine] that runs the supplied
 * handler. The capture lambda receives every request URL the engine sees so
 * tests can assert on it without reaching into mock internals.
 */
internal fun fakeCore(
    serverUrl: String = "https://test.local",
    handler: MockRequestHandler,
): Pair<AnyStreamApiCore, MockEngine> {
    val engine = MockEngine { request -> handler(request) }
    val client = HttpClient(engine) {
        install(ContentNegotiation) {
            json(json)
        }
        install(WebSockets)
    }
    val sessionManager = SessionManager(InMemoryDataStore())
    sessionManager.writeToken("test-token")
    val core = AnyStreamApiCore(
        serverUrl = serverUrl,
        httpClient = client,
        sessionManager = sessionManager,
    )
    return core to engine
}

internal fun MockRequestHandleScope.respondJson(
    body: String,
    status: HttpStatusCode = HttpStatusCode.OK,
): HttpResponseData =
    respond(
        content = ByteReadChannel(body),
        status = status,
        headers = headersOf("Content-Type", "application/json"),
    )

internal class InMemoryDataStore : SessionDataStore {
    private val map = ConcurrentHashMap<String, String>()

    override fun read(key: String): String? = map[key]

    override fun write(
        key: String,
        value: String,
    ) {
        map[key] = value
    }

    override fun remove(key: String) {
        map.remove(key)
    }
}
