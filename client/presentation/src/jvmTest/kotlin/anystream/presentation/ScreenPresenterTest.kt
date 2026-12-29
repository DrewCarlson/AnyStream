/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
package anystream.presentation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.SessionDataStore
import anystream.client.SessionManager
import anystream.client.json
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.CurrentlyWatching
import anystream.models.api.HomeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MoviesResponse
import anystream.models.api.Popular
import anystream.models.api.RecentlyAdded
import anystream.models.api.TvShowResponse
import anystream.presentation.home.HomeScreenModel
import anystream.presentation.home.HomeScreenPresenter
import anystream.presentation.home.HomeScreenProps
import anystream.presentation.library.LibraryScreenModel
import anystream.presentation.library.LibraryScreenPresenter
import anystream.presentation.library.LibraryScreenProps
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.media.MediaScreenPresenter
import anystream.presentation.media.MediaScreenProps
import anystream.presentation.media.WatchedChanges
import app.cash.molecule.RecompositionMode
import app.cash.molecule.launchMolecule
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.Headers
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.http.headers
import io.ktor.util.date.GMTDate
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketExtension
import io.ktor.websocket.WebSocketSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.minutes

private val movies = Library(LibraryId("movies"), MediaKind.MOVIE, "Movies")
private val newLibrary = Library(LibraryId("new"), MediaKind.MOVIE, "New")
private val emptyHome = HomeResponse(
    currentlyWatching = CurrentlyWatching(emptyList(), emptyMap(), emptyMap(), emptyList()),
    recentlyAdded = RecentlyAdded(emptyMap(), emptyList()),
    popular = Popular(emptyMap(), emptyList()),
)

class ScreenPresenterTest :
    FunSpec({
        test("home reports an empty library") {
            val server = FakeServer()
            server.bodies["/api/home"] = { json.encodeToString(emptyHome) }

            val presenter = HomeScreenPresenter(server.client())
            val props = HomeScreenProps(server.changes())
            present({ presenter.model(props) }) { models ->
                models.awaitModel<HomeScreenModel.Empty>()
            }
        }

        test("home recovers from a failure when retried") {
            val server = FakeServer()
            val home = HomeResponse(
                currentlyWatching = emptyHome.currentlyWatching,
                recentlyAdded = RecentlyAdded(emptyMap(), listOf(show("a"))),
                popular = emptyHome.popular,
            )

            val presenter = HomeScreenPresenter(server.client())
            val props = HomeScreenProps(server.changes())
            present({ presenter.model(props) }) { models ->
                val failed = models.awaitModel<HomeScreenModel.LoadingFailed>()
                server.bodies["/api/home"] = { json.encodeToString(home) }
                failed.onRetry()
                models
                    .awaitModel<HomeScreenModel.Loaded>()
                    .recentlyAdded.tvShows.size shouldBe 1
            }
        }

        test("a library missing from the stored list is looked up on the server") {
            val server = FakeServer(stored = listOf(movies))
            server.libraries = listOf(movies, newLibrary)
            server.bodies["/api/library/new"] = { emptyMovies() }

            val presenter = LibraryScreenPresenter(server.client())
            val props = LibraryScreenProps(newLibrary.id, server.changes())
            present({ presenter.model(props) }) { models ->
                models.awaitModel<LibraryScreenModel.Loaded>().library shouldBe newLibrary
            }
        }

        test("a library the server does not know is not found") {
            val server = FakeServer()

            val presenter = LibraryScreenPresenter(server.client())
            val props = LibraryScreenProps(newLibrary.id, server.changes())
            present({ presenter.model(props) }) { models ->
                models.awaitModel<LibraryScreenModel.NotFound>()
            }
        }

        test("a library recovers from a failure when retried") {
            val server = FakeServer()

            val presenter = LibraryScreenPresenter(server.client())
            val props = LibraryScreenProps(movies.id, server.changes())
            present({ presenter.model(props) }) { models ->
                val failed = models.awaitModel<LibraryScreenModel.LoadingFailed>()
                server.bodies["/api/library/movies"] = { emptyMovies() }
                failed.onRetry()
                models.awaitModel<LibraryScreenModel.Loaded>().library shouldBe movies
            }
        }

        test("details recovers from a failure when retried") {
            val server = FakeServer()

            val presenter = MediaScreenPresenter(server.client())
            val props = MediaScreenProps(MetadataId("a"), server.changes())
            present({ presenter.model(props) }) { models ->
                val failed = models.awaitModel<MediaScreenModel.LoadingFailed>()
                server.bodies["/api/media/a"] = { details("a") }
                failed.onRetry()
                models.awaitModel<MediaScreenModel.Loaded>().response.title shouldBe "a"
            }
        }

        test("details that were removed or are hidden can't be loaded again") {
            val server = FakeServer()
            server.missing += "/api/media/a"

            val presenter = MediaScreenPresenter(server.client())
            val props = MediaScreenProps(MetadataId("a"), server.changes())
            present({ presenter.model(props) }) { models ->
                models.awaitModel<MediaScreenModel.NotFound>()
            }
        }

        test("details shows loading instead of the previous title") {
            val server = FakeServer()
            val secondTitle = CompletableDeferred<String>()
            server.bodies["/api/media/a"] = { details("a") }
            server.bodies["/api/media/b"] = { secondTitle.await() }

            val presenter = MediaScreenPresenter(server.client())
            var props by mutableStateOf(MediaScreenProps(MetadataId("a"), server.changes()))
            present({ presenter.model(props) }) { models ->
                models.awaitModel<MediaScreenModel.Loaded>().response.title shouldBe "a"
                props = MediaScreenProps(MetadataId("b"), props.changes)
                models.awaitModel<MediaScreenModel.Loading>()
                secondTitle.complete(details("b"))
                models.awaitModel<MediaScreenModel.Loaded>().response.title shouldBe "b"
            }
        }
    })

internal fun details(id: String): String =
    json.encodeToString<MediaLookupResponse>(TvShowResponse(tvShow = show(id), seasons = emptyList()))

private fun emptyMovies(): String = json.encodeToString(MoviesResponse(emptyList(), emptyMap(), 0, 0, 0))

/** In the virtual time of [present], so a slow computer doesn't matter. */
internal suspend inline fun <reified T : Any> StateFlow<Any>.awaitModel(crossinline predicate: (T) -> Boolean = { true }): T =
    withTimeout(1.minutes) { first { it is T && predicate(it) } as T }

/** Runs [model] and [block] on the same thread like the apps do, nothing changes until [block] waits. */
internal fun present(
    model: @Composable () -> Any,
    block: suspend (StateFlow<Any>) -> Unit,
) = runTest { block(backgroundScope.launchMolecule(RecompositionMode.Immediate, body = model)) }

/** What the server answers continues on the thread that asked. */
internal fun FakeServer.changes(client: AnyStreamClient = client()) = WatchedChanges(client, CoroutineScope(Dispatchers.Unconfined))

/** Answers with the registered [bodies] by path, and an error for any other path. */
internal class FakeServer(
    private val stored: List<Library>? = null,
    private val signedIn: Boolean = true,
) {
    @Volatile
    var libraries: List<Library> = listOf(movies)
    val bodies = java.util.concurrent.ConcurrentHashMap<String, suspend () -> String>().apply {
        put("/api/library") { json.encodeToString(libraries) }
    }

    val contentTypes = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** By path, called for every connection. */
    val sockets = java.util.concurrent.ConcurrentHashMap<String, () -> WebSocketSession>()

    /** By path, the session that comes with an answer. */
    val tokens = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Paths that are answered with 404. */
    val missing: MutableSet<String> = java.util.concurrent.ConcurrentHashMap
        .newKeySet()

    /** Statuses of paths that also have a body. */
    val statuses = java.util.concurrent.ConcurrentHashMap<String, HttpStatusCode>()

    val requests = java.util.concurrent.CopyOnWriteArrayList<HttpRequestData>()

    /** Of the last [client]. */
    lateinit var session: SessionManager
        private set

    private var dataStore: SessionDataStore = InMemoryDataStore()

    fun client(): AnyStreamClient {
        dataStore = InMemoryDataStore()
        if (stored != null) dataStore.write("libraries", json.encodeToString(stored))
        val sessionManager = SessionManager(dataStore)
        session = sessionManager
        if (signedIn) {
            sessionManager.writeToken("test-token")
            sessionManager.writeUser(UserPublic(UserId("user"), "user", "User"))
        }
        return create(sessionManager)
    }

    /** The app was closed, and is started again with what the last [client] has stored. */
    fun restartedClient(): AnyStreamClient = create(SessionManager(dataStore).also { session = it })

    private fun create(sessionManager: SessionManager): AnyStreamClient {
        val config = MockEngineConfig().apply { dispatcher = Dispatchers.Unconfined }
        config.addHandler { request ->
            requests += request
            sockets[request.url.encodedPath]?.let { connect ->
                val session = connect()
                return@addHandler HttpResponseData(
                    statusCode = HttpStatusCode.SwitchingProtocols,
                    requestTime = GMTDate(),
                    headers = Headers.Empty,
                    version = HttpProtocolVersion.HTTP_1_1,
                    body = session,
                    callContext = session.coroutineContext,
                )
            }
            val body = bodies[request.url.encodedPath]
            respond(
                content = body?.invoke().orEmpty(),
                status = when {
                    request.url.encodedPath in missing -> HttpStatusCode.NotFound
                    body == null -> HttpStatusCode.InternalServerError
                    else -> statuses[request.url.encodedPath] ?: HttpStatusCode.OK
                },
                headers = headers {
                    append("Content-Type", contentTypes[request.url.encodedPath] ?: "application/json")
                    tokens[request.url.encodedPath]?.let { append("as-user-session", it) }
                },
            )
        }
        return AnyStreamClient(
            serverUrl = "https://test.local",
            httpClient = HttpClient(MockEngine(config)) { install(WebSockets) },
            sessionManager = sessionManager,
            dataStore = dataStore,
            dispatcher = Dispatchers.Unconfined,
        )
    }
}

/** The side of the server. */
internal open class FakeSocket : WebSocketSession {
    override val coroutineContext: CoroutineContext = Dispatchers.Unconfined + Job()
    override val incoming = Channel<Frame>(Channel.UNLIMITED)
    override val outgoing = Channel<Frame>(Channel.UNLIMITED)
    override val extensions: List<WebSocketExtension<*>> = emptyList()
    override var masking = false
    override var maxFrameSize = Long.MAX_VALUE

    override suspend fun flush() = Unit

    @Deprecated("Use cancel() instead.", ReplaceWith("cancel()", "kotlinx.coroutines.cancel"))
    override fun terminate() = Unit
}

private class InMemoryDataStore : SessionDataStore {
    private val data = java.util.concurrent.ConcurrentHashMap<String, String>()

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
