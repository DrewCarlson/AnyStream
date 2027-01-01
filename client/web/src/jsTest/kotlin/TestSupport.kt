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
package anystream

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import anystream.client.AnyStreamClient
import anystream.client.SessionDataStore
import anystream.client.SessionManager
import anystream.client.pairing.NearbyPairing
import anystream.client.pairing.NearbyPairingAnswer
import anystream.client.pairing.NearbyPairingCode
import anystream.components.Toaster
import anystream.components.ToasterContainer
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.state.LocalMediaImageVersions
import anystream.state.MediaImageVersions
import app.softwork.routingcompose.Path
import app.softwork.routingcompose.Router
import app.softwork.routingcompose.route
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpMethod
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.util.date.GMTDate
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketExtension
import io.ktor.websocket.WebSocketSession
import kotlinx.browser.window
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.await
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import org.w3c.dom.Element
import org.w3c.dom.HTMLElement
import org.w3c.dom.asList
import kotlin.coroutines.CoroutineContext
import kotlin.js.Promise
import kotlin.js.json

/** Compose and the browser need a few frames to settle. */
internal suspend fun settle(milliseconds: Int = 200) {
    Promise<Unit> { resolve, _ -> window.setTimeout({ resolve(Unit) }, milliseconds) }.await()
}

/** Until [condition] is true or it took too long, which the next assertion then reports. */
internal suspend fun waitUntil(condition: () -> Boolean) {
    repeat(30) {
        if (condition()) return
        settle(50)
    }
}

internal fun Element.all(selector: String) = querySelectorAll(selector).asList().map { it as HTMLElement }

internal class FakeRouter(
    private val path: String = "/",
) : Router {
    val opened = mutableListOf<String>()

    override val currentPath get() = Path(path, null)

    override fun navigate(
        to: String,
        hide: Boolean,
        replace: Boolean,
    ) {
        opened += to
    }

    @Composable
    override fun getPath(initPath: String) = remember { mutableStateOf(initPath) }
}

/** Answers with [bodies] by path, and with an error for any other path. Accepts every change that isn't [refused]. */
internal class FakeServer {
    init {
        answerLikeSafari()
    }

    val bodies = mutableMapOf<String, String>()

    /** What changes return by path. */
    val results = mutableMapOf<String, String>()
    val requests = mutableListOf<String>()

    /** The paths and queries of everything that was read. */
    val reads = mutableListOf<String>()

    /** The queries of all changes. */
    val queries = mutableListOf<String>()
    var refused = emptySet<String>()

    /** Paths that an older server doesn't know. */
    var unknown = emptySet<String>()

    /** Paths that the user may not see. */
    var forbidden = emptySet<String>()

    /** Why something isn't possible by method and path, like [requests]. */
    val failures = mutableMapOf<String, String>()

    /** What has to be decided first, by method and path like [requests]. Only the first try is answered with it. */
    val conflicts = mutableMapOf<String, String>()

    /** What changes answer by method and path, like [requests]. */
    val answers = mutableMapOf<String, String>()

    /** The bodies of all changes. */
    val changes = mutableListOf<String>()
    var beforeChange: suspend () -> Unit = {}

    /** With the path, before something is read. */
    var beforeAnswer: suspend (path: String) -> Unit = {}

    /** Answers the playback sessions. */
    var onPlayback: (suspend FakeSocket.() -> Unit)? = null

    /** Answers the connection with other devices, older servers don't know it. */
    var onDevices: (suspend FakeSocket.() -> Unit)? = null

    /** Sends what changes on the server. */
    var onNotifications: (suspend FakeSocket.() -> Unit)? = null
    private val data = mutableMapOf<String, String>()
    private val dataStore = object : SessionDataStore {
        override fun read(key: String): String? = data[key]

        override fun write(
            key: String,
            value: String,
        ) {
            data[key] = value
        }

        override fun remove(key: String) {
            data.remove(key)
        }
    }

    val session = SessionManager(dataStore).apply {
        writeToken("token")
        writeUser(UserPublic(UserId("user"), "user", "User"))
    }

    val client = AnyStreamClient(
        serverUrl = "https://test.invalid",
        httpClient = HttpClient(
            MockEngine { request ->
                val path = request.url.encodedPath
                requests += "${request.method.value} $path"
                val answer = answers[requests.last()] ?: results[path].orEmpty()
                val onPlayback = onPlayback
                if (onPlayback != null && path.startsWith("/api/ws/stream/")) return@MockEngine connect(onPlayback)
                val onDevices = onDevices
                if (onDevices != null && path == "/api/ws/devices") return@MockEngine connect(onDevices)
                val onNotifications = onNotifications
                if (onNotifications != null && path == "/api/ws/notifications") return@MockEngine connect(onNotifications)
                if (request.method != HttpMethod.Get) {
                    queries += request.url.encodedQuery
                    changes += request.body.toByteArray().decodeToString()
                    beforeChange()
                }
                if (request.method == HttpMethod.Get) {
                    reads += "$path?${request.url.encodedQuery}"
                    beforeAnswer(path)
                }
                val body = if (request.method == HttpMethod.Get) bodies[path] else answer.takeIf { path !in refused }
                val conflict = conflicts.remove("${request.method.value} $path")
                val failure = failures["${request.method.value} $path"]
                respond(
                    content = conflict ?: failure ?: body.takeIf { path !in forbidden }.orEmpty(),
                    status = when {
                        conflict != null -> HttpStatusCode.Conflict
                        failure != null -> HttpStatusCode.BadRequest
                        path in forbidden -> HttpStatusCode.Forbidden
                        path in unknown -> HttpStatusCode.NotFound
                        body == null -> HttpStatusCode.InternalServerError
                        else -> HttpStatusCode.OK
                    },
                    headers = headersOf("Content-Type", "application/json"),
                )
            },
        ),
        sessionManager = session,
        dataStore = dataStore,
    )
}

/** A connection as the client sees it. */
internal class FakeSocket(
    override val coroutineContext: CoroutineContext,
) : WebSocketSession {
    override val incoming = Channel<Frame>(Channel.UNLIMITED)
    override val outgoing = Channel<Frame>(Channel.UNLIMITED)
    override val extensions: List<WebSocketExtension<*>> = emptyList()
    override var masking = false
    override var maxFrameSize = Long.MAX_VALUE

    override suspend fun flush() = Unit

    @Deprecated("Use cancel() instead.", ReplaceWith("cancel()", "kotlinx.coroutines.cancel"), DeprecationLevel.ERROR)
    override fun terminate() = Unit
}

private fun MockRequestHandleScope.connect(onOpen: suspend FakeSocket.() -> Unit): HttpResponseData {
    val context = Job() + Dispatchers.Default
    val socket = FakeSocket(context)
    CoroutineScope(context).launch { socket.onOpen() }
    return HttpResponseData(
        statusCode = HttpStatusCode.SwitchingProtocols,
        requestTime = GMTDate(),
        headers = headersOf(),
        version = HttpProtocolVersion.HTTP_1_1,
        body = socket,
        callContext = context,
    )
}

/** For everything that starts playback, the answers are cached for the whole page. */
internal fun answerLikeSafari() {
    val decodingInfo = { configuration: dynamic ->
        val contentType = (configuration.video ?: configuration.audio).contentType as String
        Promise.resolve(json("supported" to ("avc3" !in contentType), "smooth" to true))
    }
    js("Object").defineProperty(
        js("navigator"),
        "mediaCapabilities",
        json("value" to json("decodingInfo" to decodingInfo), "configurable" to true),
    )
}

/** What the app provides to every screen. */
@Composable
internal fun FakeApp(
    client: AnyStreamClient,
    router: Router,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalAnyStreamClient provides client,
        LocalMediaImageVersions provides remember { MediaImageVersions() },
    ) {
        ToasterContainer(remember { Toaster() }) {
            router.route("/") { noMatch { content() } }
        }
    }
}

/** Browsers can't reach other devices. */
internal object FakeNoPairing : NearbyPairing {
    override fun codes(onServer: suspend (serverUrl: String) -> NearbyPairingAnswer): Flow<String?> = emptyFlow()

    override suspend fun send(
        code: NearbyPairingCode,
        serverUrl: String,
    ): NearbyPairingAnswer? = null
}
