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
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.browser.window
import kotlinx.coroutines.await
import org.w3c.dom.Element
import org.w3c.dom.HTMLElement
import org.w3c.dom.asList
import kotlin.js.Promise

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

internal class FakeRouter : Router {
    val opened = mutableListOf<String>()

    override val currentPath get() = Path("/", null)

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
    val bodies = mutableMapOf<String, String>()
    val requests = mutableListOf<String>()
    var refused = emptySet<String>()
    var beforeChange: suspend () -> Unit = {}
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

    val client = AnyStreamClient(
        serverUrl = "https://test.invalid",
        httpClient = HttpClient(
            MockEngine { request ->
                val path = request.url.encodedPath
                requests += "${request.method.value} $path"
                if (request.method != HttpMethod.Get) beforeChange()
                val body = if (request.method == HttpMethod.Get) bodies[path] else "".takeIf { path !in refused }
                respond(
                    content = body.orEmpty(),
                    status = if (body == null) HttpStatusCode.InternalServerError else HttpStatusCode.OK,
                    headers = headersOf("Content-Type", "application/json"),
                )
            },
        ),
        sessionManager = SessionManager(dataStore).apply {
            writeToken("token")
            writeUser(UserPublic(UserId("user"), "user", "User"))
        },
        dataStore = dataStore,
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
