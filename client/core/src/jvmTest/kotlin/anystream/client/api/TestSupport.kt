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
): HttpResponseData = respond(
    content = ByteReadChannel(body),
    status = status,
    headers = headersOf("Content-Type", "application/json"),
)

internal class InMemoryDataStore : SessionDataStore {
    private val map = mutableMapOf<String, String>()

    override fun read(key: String): String? = map[key]

    override fun write(key: String, value: String) {
        map[key] = value
    }

    override fun remove(key: String) {
        map.remove(key)
    }
}
