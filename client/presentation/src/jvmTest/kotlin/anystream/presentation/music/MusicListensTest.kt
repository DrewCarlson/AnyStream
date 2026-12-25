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
package anystream.presentation.music

import anystream.client.json
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicAlbumsResponse
import anystream.models.api.MusicArtistsResponse
import anystream.models.api.MusicListensResponse
import anystream.models.api.MusicMixResponse
import anystream.models.api.MusicTrack
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.present
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import kotlinx.coroutines.CompletableDeferred

private const val LISTENS = "/api/music/library/music/listens"
private const val MIX = "/api/music/mix"

private val library = Library(LibraryId("music"), MediaKind.MUSIC, "Music")
private val album = MusicAlbum(MetadataId("album"), "Album", MetadataId("artist"), "Artist")
private val listens = MusicListensResponse(recentAlbums = listOf(album))

private fun musicServer() =
    FakeServer(stored = listOf(library)).apply {
        libraries = listOf(library)
        bodies["/api/music/library/music/albums"] = { json.encodeToString(MusicAlbumsResponse(listOf(album), 1)) }
        bodies["/api/music/library/music/artists"] = { json.encodeToString(MusicArtistsResponse(emptyList(), 0)) }
    }

class MusicListensTest :
    FunSpec({
        test("the library shows what was played, but not above filtered albums or artists") {
            val server = musicServer()
            server.bodies[LISTENS] = { json.encodeToString(listens) }
            val session = MusicLibrarySession()
            val presenter = MusicLibraryScreenPresenter(server.client())
            present({ presenter.model(MusicLibraryScreenProps(library, session)) }) { models ->
                val loaded = models.awaitModel<MusicLibraryScreenModel.Loaded> { it.listens == listens }
                loaded.onSelectionChange(MusicSelection(showsArtists = true))
                models.awaitModel<MusicLibraryScreenModel.Loaded> { it.loadedSelection.showsArtists }.listens shouldBe null
                loaded.onSelectionChange(MusicSelection(query = LibraryQuery(decade = 1990)))
                models.awaitModel<MusicLibraryScreenModel.Loaded> { it.loadedSelection.query.decade == 1990 }.listens shouldBe null
                loaded.onSelectionChange(MusicSelection())

                val newer = MusicListensResponse(topAlbums = listOf(album))
                server.bodies[LISTENS] = { json.encodeToString(newer) }
                models.awaitModel<MusicLibraryScreenModel.Loaded> { it.listens == listens }.onRefresh()
                models.awaitModel<MusicLibraryScreenModel.Loaded> { it.listens == newer }
            }
            // Returning shows it at once.
            server.bodies -= LISTENS
            present({ presenter.model(MusicLibraryScreenProps(library, session)) }) { models ->
                models.awaitModel<MusicLibraryScreenModel.Loaded>().listens?.topAlbums shouldBe listOf(album)
            }
        }

        test("an older server has a library without listens") {
            val server = musicServer()
            server.bodies[LISTENS] = { "<!doctype html><html></html>" }
            server.contentTypes[LISTENS] = "text/html"
            val presenter = MusicLibraryScreenPresenter(server.client())
            present({ presenter.model(MusicLibraryScreenProps(library, MusicLibrarySession())) }) { models ->
                models.awaitModel<MusicLibraryScreenModel.Loaded>().listens shouldBe MusicListensResponse()
            }
        }

        test("a mix is played, or tells that it failed") {
            val server = musicServer()
            val client = server.client()
            val played = CompletableDeferred<List<MusicTrack>>()
            present({ produceMusicMix(client) }) { models ->
                models.awaitModel<MusicMixModel>().onPlay(MetadataId("artist")) { played.complete(it) }
                models.awaitModel<MusicMixModel> { it.message != null && !it.isLoading }.onMessageShown()

                val tracks = listOf(track("a"), track("b"))
                server.bodies[MIX] = { json.encodeToString(MusicMixResponse(tracks)) }
                models.awaitModel<MusicMixModel> { it.message == null }.onPlay(MetadataId("artist")) { played.complete(it) }
                played.await() shouldBe tracks
            }
            server.requests
                .last { it.url.encodedPath == MIX }
                .url.parameters["from"] shouldBe "artist"
        }

        test("the listening history is cleared") {
            val path = "/api/music/listens"
            val server = musicServer()
            val client = server.client()
            present({ rememberListensRemoval(client.musicListens) }) { models ->
                models.awaitModel<ListensRemoval>().onRemove()
                models.awaitModel<ListensRemoval> { "Couldn't" in it.status }
                server.bodies[path] = { "" }
                models.awaitModel<ListensRemoval>().onRemove()
                models.awaitModel<ListensRemoval> { it.status == "Listening history cleared" }
            }
            server.requests.count { it.url.encodedPath == path && it.method == HttpMethod.Delete } shouldBe 2
        }
    })
