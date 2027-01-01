/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
import anystream.models.LibraryFilters
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicAlbumResponse
import anystream.models.api.MusicAlbumsResponse
import anystream.models.api.MusicArtist
import anystream.models.api.MusicArtistsResponse
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.core.LastLoaded
import anystream.presentation.library.Paging
import anystream.presentation.present
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Duration.Companion.seconds

private const val ALBUMS = "/api/music/library/music/albums"
private const val ARTISTS = "/api/music/library/music/artists"

private val library = Library(LibraryId("music"), MediaKind.MUSIC, "Music")

private fun album(id: String) = MusicAlbum(MetadataId(id), id, MetadataId("artist"), "Artist")

private fun albums(
    ids: List<String>,
    total: Int = ids.size,
) = json.encodeToString(MusicAlbumsResponse(ids.map(::album), total))

private fun musicServer() =
    FakeServer(stored = listOf(library)).apply {
        libraries = listOf(library)
        bodies[ALBUMS] = { albums(listOf("a", "b"), total = 3) }
        bodies[ARTISTS] = { json.encodeToString(MusicArtistsResponse(listOf(MusicArtist(MetadataId("x"), "X", 2)), 1)) }
        bodies["/api/library/music/filters"] = { json.encodeToString(LibraryFilters(decades = listOf(1990))) }
    }

private suspend fun presentMusic(
    server: FakeServer,
    session: MusicLibrarySession = MusicLibrarySession(),
    block: suspend (StateFlow<Any>) -> Unit,
) {
    val presenter = MusicLibraryScreenPresenter(server.client())
    val props = MusicLibraryScreenProps(library, session)
    present({ presenter.model(props) }, block)
}

class MusicScreenPresentersTest :
    FunSpec({
        test("more albums are added to those that are shown") {
            val server = musicServer()
            presentMusic(server) { models ->
                val loaded = models.awaitModel<MusicLibraryScreenModel.Loaded> { it.filters.decades.isNotEmpty() }
                loaded.countLabel() shouldBe "3 albums"
                loaded.filters.decades shouldContainExactly listOf(1990)
                loaded.paging shouldBe Paging.READY
                // One has moved to this page in the meantime.
                server.bodies[ALBUMS] = { albums(listOf("b", "c"), total = 3) }
                loaded.onLoadMore()
                val more = models.awaitModel<MusicLibraryScreenModel.Loaded> { it.paging == Paging.COMPLETE }
                more.albums.map(MusicAlbum::title) shouldContainExactly listOf("a", "b", "c")
            }
        }

        test("artists replace the albums, and a failure keeps what is shown") {
            val server = musicServer()
            presentMusic(server) { models ->
                val albums = models.awaitModel<MusicLibraryScreenModel.Loaded>()
                albums.onSelectionChange(albums.selection.copy(showsArtists = true))
                val artists = models.awaitModel<MusicLibraryScreenModel.Loaded> { it.artists.isNotEmpty() }
                artists.albums shouldBe emptyList()
                artists.countLabel() shouldBe "1 artist"

                server.bodies -= ALBUMS
                val query = LibraryQuery(LibrarySort.ARTIST)
                artists.onSelectionChange(MusicSelection(query = query))
                val failed = models.awaitModel<MusicLibraryScreenModel.Loaded> { it.message != null }
                failed.artists.size shouldBe 1
                failed.selection.showsArtists shouldBe true
            }
            server.requests
                .last { it.url.encodedPath == ALBUMS }
                .url.parameters["sort"] shouldBe "ARTIST"
        }

        test("a letter loads the albums up to it, artists have none") {
            val server = musicServer()
            val ids = List(300) { "album-$it" }
            server.bodies["/api/library/music/letters"] = { """{"A":0,"T":200}""" }
            server.bodies[ALBUMS] = { albums(ids.take(120), total = 300) }
            presentMusic(server) { models ->
                val loaded = models.awaitModel<MusicLibraryScreenModel.Loaded> { !it.letters.isNullOrEmpty() }
                server.bodies[ALBUMS] = { albums(ids.drop(120), total = 300) }
                loaded.onJumpTo(200)
                val jumped = models.awaitModel<MusicLibraryScreenModel.Loaded> { it.paging == Paging.COMPLETE }
                jumped.albums.map(MusicAlbum::title) shouldContainExactly ids
                jumped.onSelectionChange(MusicSelection(showsArtists = true))
                models.awaitModel<MusicLibraryScreenModel.Loaded> { it.artists.isNotEmpty() && it.letters?.isEmpty() == true }
            }
            val jump = server.requests.first { it.url.encodedPath == ALBUMS && it.url.parameters["offset"] == "120" }
            jump.url.parameters["limit"] shouldBe "200"
        }

        test("the list of artists is opened again") {
            val server = musicServer()
            val selections = server.client().librarySelections
            val user = UserId("user")
            presentMusic(server, MusicLibrarySessions(selections, user)[library.id]) { models ->
                models.awaitModel<MusicLibraryScreenModel.Loaded>().onSelectionChange(MusicSelection(showsArtists = true))
                models.awaitModel<MusicLibraryScreenModel.Loaded> { it.artists.isNotEmpty() }
            }
            MusicLibrarySessions(selections, user)[library.id].selection shouldBe MusicSelection(showsArtists = true)
        }

        test("a library of an older server is empty") {
            val server = musicServer()
            server.bodies[ALBUMS] = { "<!doctype html><html></html>" }
            server.contentTypes[ALBUMS] = "text/html"
            presentMusic(server) { models ->
                val loaded = models.awaitModel<MusicLibraryScreenModel.Loaded>()
                loaded.albums shouldBe emptyList()
                loaded.paging shouldBe Paging.COMPLETE
            }
        }

        test("an unexpected answer neither ends nor empties a list that was loaded") {
            val server = musicServer()
            presentMusic(server) { models ->
                val loaded = models.awaitModel<MusicLibraryScreenModel.Loaded>()
                server.bodies[ALBUMS] = { "<!doctype html><html></html>" }
                server.contentTypes[ALBUMS] = "text/html"
                loaded.onLoadMore()
                val failed = models.awaitModel<MusicLibraryScreenModel.Loaded> { it.paging == Paging.FAILED }
                failed.albums.map(MusicAlbum::title) shouldContainExactly listOf("a", "b")
                failed.countLabel() shouldBe "3 albums"
                failed.onRefresh()
                val kept = models.awaitModel<MusicLibraryScreenModel.Loaded> { it.message != null }
                kept.albums.size shouldBe 2

                server.contentTypes.remove(ALBUMS)
                server.bodies[ALBUMS] = { albums(listOf("c"), total = 3) }
                kept.onLoadMore()
                val more = models.awaitModel<MusicLibraryScreenModel.Loaded> { it.paging == Paging.COMPLETE }
                more.albums.map(MusicAlbum::title) shouldContainExactly listOf("a", "b", "c")
            }
        }

        test("an album loads again after a failure and is not found on older servers") {
            val server = musicServer()
            val presenter = AlbumScreenPresenter(server.client())
            present({ presenter.model(MusicDetailsProps(MetadataId("a"))) }) { models ->
                val failed = models.awaitModel<AlbumScreenModel> { it.state is MusicState.LoadingFailed }
                server.bodies["/api/music/albums/a"] = { json.encodeToString(MusicAlbumResponse(album("a"), listOf(track("t")))) }
                (failed.state as MusicState.LoadingFailed).onRetry()
                val loaded = models.awaitModel<AlbumScreenModel> { it.state is MusicState.Loaded }
                (loaded.state as MusicState.Loaded)
                    .content
                    .discs()
                    .single()
                    .first shouldBe null
            }
            server.bodies["/api/music/albums/old"] = { "<!doctype html><html></html>" }
            server.contentTypes["/api/music/albums/old"] = "text/html"
            present({ presenter.model(MusicDetailsProps(MetadataId("old"))) }) { models ->
                models.awaitModel<AlbumScreenModel> { it.state == MusicState.NotFound }
            }
        }

        test("an album that is shown stays after an unexpected answer, unless it's gone") {
            val server = musicServer()
            val path = "/api/music/albums/a"
            server.bodies[path] = { json.encodeToString(MusicAlbumResponse(album("a"), listOf(track("t")))) }
            val presenter = AlbumScreenPresenter(server.client())
            val props = MusicDetailsProps(MetadataId("a"), LastLoaded())
            present({ presenter.model(props) }) { models -> models.awaitModel<AlbumScreenModel> { it.state is MusicState.Loaded } }

            server.bodies[path] = { "<!doctype html><html></html>" }
            server.contentTypes[path] = "text/html"
            present({ presenter.model(props) }) { models ->
                delay(1.seconds)
                (models.awaitModel<AlbumScreenModel>().state is MusicState.Loaded) shouldBe true
            }
            server.requests.count { it.url.encodedPath == path } shouldBe 2

            server.contentTypes.remove(path)
            server.missing += path
            present({ presenter.model(props) }) { models ->
                models.awaitModel<AlbumScreenModel> { it.state == MusicState.NotFound }
            }
        }

        test("tracks are grouped by disc only when there are several") {
            val tracks = listOf(track("a").copy(disc = 1), track("b").copy(disc = 2), track("c").copy(disc = 2))
            MusicAlbumResponse(album("x"), tracks).discs().map { (disc, tracks) -> disc to tracks.size } shouldContainExactly
                listOf(1 to 1, 2 to 2)
        }
    })
