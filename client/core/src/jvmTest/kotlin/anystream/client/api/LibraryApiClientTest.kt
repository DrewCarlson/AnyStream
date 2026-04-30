package anystream.client.api

import anystream.client.SessionDataStore
import anystream.client.SessionManager
import anystream.client.json
import anystream.commands.CommandAcceptance
import anystream.models.DirectoryId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.http.HttpStatusCode
import io.ktor.http.fullPath
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import io.ktor.utils.io.ByteReadChannel
import io.kotest.matchers.shouldBe

private const val ACCEPTED_JSON =
    """{"type":"anystream.commands.CommandAcceptance.Accepted","jobId":3}"""

class LibraryApiClientTest : FunSpec({
    test("scanDirectory parses CommandAcceptance response") {
        val engine = MockEngine { _ ->
            respond(
                content = ByteReadChannel(ACCEPTED_JSON),
                status = HttpStatusCode.OK,
                headers = headersOf("Content-Type", "application/json"),
            )
        }
        val httpClient = HttpClient(engine) {
            install(ContentNegotiation) { json(json) }
            install(WebSockets)
        }
        val sessionManager = SessionManager(object : SessionDataStore {
            private val data = mutableMapOf<String, String>()
            override fun read(key: String): String? = data[key]
            override fun write(key: String, value: String) { data[key] = value }
            override fun remove(key: String) { data.remove(key) }
        })
        sessionManager.writeToken("t")
        val core = AnyStreamApiCore(
            serverUrl = "https://test.local",
            httpClient = httpClient,
            sessionManager = sessionManager,
        )
        val library = LibraryApiClient(core, sessionDataStoreOf())

        val acceptance = library.scanDirectory(DirectoryId("d-1"))

        acceptance.shouldBeInstanceOf<CommandAcceptance.Accepted>()
        engine.requestHistory[0].url.fullPath shouldBe "/api/library/directory/d-1/scan"
    }
})

private fun sessionDataStoreOf(): SessionDataStore = object : SessionDataStore {
    private val data = mutableMapOf<String, String>()
    override fun read(key: String): String? = data[key]
    override fun write(key: String, value: String) { data[key] = value }
    override fun remove(key: String) { data.remove(key) }
}
