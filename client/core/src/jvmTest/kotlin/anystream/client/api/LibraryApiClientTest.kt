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

import anystream.client.AnyStreamClientException
import anystream.client.SessionDataStore
import anystream.client.SessionManager
import anystream.client.json
import anystream.commands.CommandAcceptance
import anystream.models.DirectoryId
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.LibraryNfoOptions
import anystream.models.api.MissingFile
import anystream.models.api.MissingFilesResponse
import anystream.models.api.RemoveMissingFilesResponse
import anystream.models.api.WatchlistResponse
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.fullPath
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import java.io.IOException
import kotlin.time.Duration.Companion.seconds

private const val ACCEPTED_JSON =
    """{"type":"anystream.commands.CommandAcceptance.Accepted","jobId":3}"""

class LibraryApiClientTest :
    FunSpec({
        test("scan and match requests parse command acceptance responses") {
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

                override fun write(
                    key: String,
                    value: String,
                ) {
                    data[key] = value
                }

                override fun remove(key: String) {
                    data.remove(key)
                }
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
            library
                .matchFor(anystream.models.MediaLinkId("file-1"), "wire:movie:1")
                .shouldBeInstanceOf<CommandAcceptance.Accepted>()
            engine.requestHistory[1].url.fullPath shouldBe "/api/medialink/file-1/matches"
        }

        test("missing files are listed and removed for a library") {
            val missing = MissingFilesResponse(listOf(MissingFile(MediaLinkId("a"), "/a.mkv", 1)), total = 1, keptDays = 30)
            val removed = RemoveMissingFilesResponse(removed = 1, kept = 0)
            val (core, engine) = fakeCore { request ->
                respondJson(if (request.method == HttpMethod.Delete) json.encodeToString(removed) else json.encodeToString(missing))
            }
            val library = LibraryApiClient(core, sessionDataStoreOf())

            library.getMissingFiles(LibraryId("movies")) shouldBe missing
            library.removeMissingFiles(LibraryId("movies")) shouldBe removed
            engine.requestHistory.map { it.url.fullPath }.distinct() shouldBe listOf("/api/library/movies/missing")
        }

        test("letters are asked for with the filters of the list") {
            val (core, engine) = fakeCore { respondJson("""{"#":0,"T":12}""") }
            val library = LibraryApiClient(core, sessionDataStoreOf())

            val query = LibraryQuery(isStarted = true, isHdr = true, audioLanguage = "eng")
            library.getLetters(LibraryId("movies"), query) shouldBe mapOf("#" to 0, "T" to 12)
            val url = engine.requestHistory.single().url
            url.encodedPath shouldBe "/api/library/movies/letters"
            listOf("sort", "isStarted", "isHdr", "audioLanguage", "watched").map { url.parameters[it] } shouldBe
                listOf("TITLE", "true", "true", "eng", null)
        }

        test("writing NFO files is read and changed for a library") {
            val (core, engine) = fakeCore { request ->
                respondJson(if (request.method == HttpMethod.Get) """{"writesFiles":false}""" else "")
            }
            val library = LibraryApiClient(core, sessionDataStoreOf())

            library.getNfoOptions(LibraryId("movies")) shouldBe LibraryNfoOptions(writesFiles = false)
            library.setNfoOptions(LibraryId("movies"), LibraryNfoOptions(writesFiles = true))
            engine.requestHistory.map { "${it.method.value} ${it.url.fullPath}" } shouldBe
                listOf("GET /api/library/movies/nfo", "PUT /api/library/movies/nfo")
            engine.requestHistory
                .last()
                .body
                .toByteArray()
                .decodeToString() shouldBe """{"writesFiles":true}"""
        }

        test("titles are added to the watchlist and removed") {
            val (core, engine) = fakeCore { respondJson("") }
            val library = LibraryApiClient(core, sessionDataStoreOf())

            listOf(true, false).forEach { library.setInWatchlist(MetadataId("movie"), it) }
            engine.requestHistory.map { "${it.method.value} ${it.url.fullPath}" } shouldBe
                listOf("PUT /api/watchlist/movie", "DELETE /api/watchlist/movie")
        }

        test("an older server has no watchlist of its own") {
            suspend fun read(respond: MockRequestHandleScope.() -> HttpResponseData): WatchlistResponse? {
                val (core, _) = fakeCore { respond() }
                return LibraryApiClient(core, sessionDataStoreOf()).getWatchlist()
            }
            read { respondJson("""{"items":[]}""") } shouldBe WatchlistResponse(emptyList())
            read { respondJson("", HttpStatusCode.NotFound) } shouldBe null
            read { respondJson("", HttpStatusCode.MethodNotAllowed) } shouldBe null
            // Unknown paths can lead to the web client.
            read { respond("<html></html>", headers = headersOf("Content-Type", "text/html; charset=UTF-8")) } shouldBe null
            shouldThrow<AnyStreamClientException> { read { respondJson("", HttpStatusCode.InternalServerError) } }
        }

        test("the stored library list is replaced by the server list") {
            val (core, _) = fakeCore { respondJson(json.encodeToString(listOf(moviesLibrary, newLibrary))) }
            val dataStore = sessionDataStoreOf()
            dataStore.write("libraries", json.encodeToString(listOf(moviesLibrary)))
            core.sessionManager.writeUser(testUser)

            val library = LibraryApiClient(core, dataStore)

            withTimeout(5.seconds) { library.libraries.first { newLibrary in it } }
            json.decodeFromString<List<Library>>(dataStore.read("libraries")!!) shouldBe listOf(moviesLibrary, newLibrary)
        }

        test("the stored library list is used when the server cannot be reached") {
            val (core, _) = fakeCore { throw IOException("offline") }
            val dataStore = sessionDataStoreOf()
            dataStore.write("libraries", json.encodeToString(listOf(moviesLibrary)))
            core.sessionManager.writeUser(testUser)

            val library = LibraryApiClient(core, dataStore)

            withTimeout(5.seconds) { runCatching { library.getLibraries() } }
            library.libraries.value shouldBe listOf(moviesLibrary)
            json.decodeFromString<List<Library>>(dataStore.read("libraries")!!) shouldBe listOf(moviesLibrary)
        }
    })

private val testUser = UserPublic(UserId("user"), "user", "User")
private val moviesLibrary = Library(LibraryId("movies"), MediaKind.MOVIE, "Movies")
private val newLibrary = Library(LibraryId("new"), MediaKind.TV, "New")

private fun sessionDataStoreOf(): SessionDataStore =
    object : SessionDataStore {
        private val data = mutableMapOf<String, String>()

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
