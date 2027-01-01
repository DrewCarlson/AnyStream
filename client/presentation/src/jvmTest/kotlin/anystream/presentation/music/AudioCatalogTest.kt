/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserListId
import anystream.models.api.Audiobook
import anystream.models.api.AudiobookPart
import anystream.models.api.AudiobookProgress
import anystream.models.api.AudiobookResponse
import anystream.models.api.AudiobooksResponse
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicAlbumResponse
import anystream.models.api.MusicAlbumsResponse
import anystream.models.api.MusicArtist
import anystream.models.api.MusicArtistResponse
import anystream.models.api.MusicPlaylistResponse
import anystream.models.api.MusicResults
import anystream.models.api.Playlist
import anystream.models.api.SearchResponse
import anystream.presentation.FakeServer
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private val music = Library(LibraryId("music"), MediaKind.MUSIC, "Music")
private val books = Library(LibraryId("books"), MediaKind.AUDIOBOOK, "Books")
private val start = Instant.fromEpochSeconds(0)
private val album = MusicAlbum(MetadataId("album"), "Album", MetadataId("artist"), "Artist")
private val artist = MusicArtist(MetadataId("artist"), "Artist")
private val tracks = listOf("a", "b").map(::track)

private fun book(
    id: String,
    progress: AudiobookProgress? = null,
) = Audiobook(MetadataId(id), id, listOf("Author"), duration = 60.minutes, addedAt = start, progress = progress)

private fun heard(minutes: Int) = AudiobookProgress(minutes.minutes, start)

private fun createServer() =
    FakeServer().apply {
        libraries = listOf(music, books)
        bodies["/api/music/library/music/albums"] = { json.encodeToString(MusicAlbumsResponse(listOf(album), total = 101)) }
        bodies["/api/music/albums/album"] = { json.encodeToString(MusicAlbumResponse(album, tracks)) }
        bodies["/api/music/artists/artist"] = { json.encodeToString(MusicArtistResponse(artist, listOf(album))) }
        bodies["/api/music/playlists"] = {
            json.encodeToString(listOf(Playlist(UserListId("empty"), "Empty", 0), Playlist(UserListId("list"), "List", 2)))
        }
        bodies["/api/music/playlists/list"] = {
            json.encodeToString(MusicPlaylistResponse(Playlist(UserListId("list"), "List", 2), tracks))
        }
        bodies["/api/audiobooks/library/books"] = {
            json.encodeToString(AudiobooksResponse(listOf(book("new"), book("started", heard(15)))))
        }
        bodies["/api/audiobooks/started"] = {
            val part = AudiobookPart(MediaLinkId("file"), ZERO, 60.minutes)
            json.encodeToString(AudiobookResponse(book("started", heard(15)), listOf(part)))
        }
    }

private suspend fun AudioCatalog.idsOf(id: String) = getChildren(id).map { it.id }

class AudioCatalogTest :
    FunSpec({
        test("the start only has what there are libraries for") {
            val server = createServer()
            val catalog = AudioCatalog(server.client())
            catalog.idsOf(AudioCatalog.ROOT_ID) shouldContainExactly listOf("playlists", "albums", "artists", "audiobooks")
            server.libraries = listOf(books)
            catalog.idsOf(AudioCatalog.ROOT_ID) shouldContainExactly listOf("audiobooks")
        }

        test("a long list goes on in another folder, and several libraries are folders") {
            val server = createServer()
            val catalog = AudioCatalog(server.client())
            catalog.idsOf("albums") shouldContainExactly listOf("album/album", "albums/music/100")
            catalog.idsOf("albums/music/100") shouldContainExactly listOf("album/album")
            server.requests
                .last { it.url.encodedPath == "/api/music/library/music/albums" }
                .url.parameters["offset"] shouldBe "100"
            server.libraries = listOf(music, Library(LibraryId("more"), MediaKind.MUSIC, "More"))
            catalog.idsOf("albums") shouldContainExactly listOf("albums/music", "albums/more")
        }

        test("a track goes on with its album or playlist") {
            val catalog = AudioCatalog(createServer().client())
            catalog.idsOf("playlists") shouldContainExactly listOf("playlist/list")
            catalog.idsOf("playlist/list") shouldContainExactly
                listOf("playlist/list/shuffle", "playlist/list/link-a", "playlist/list/link-b")
            catalog.select("playlist/list/link-b") shouldBe AudioSelection.Tracks(tracks, startIndex = 1)
            catalog.select("album/album/shuffle") shouldBe AudioSelection.Tracks(tracks, isShuffled = true)
            catalog.select("album/album/link-gone").shouldBeNull()
        }

        test("books that were started come first and show how far they are") {
            val catalog = AudioCatalog(createServer().client())
            catalog.getChildren("audiobooks").map { it.id to it.completion } shouldContainExactly
                listOf("book/started" to 0.25, "book/new" to 0.0)
            (catalog.select("book/started") as AudioSelection.Book).book.book.id shouldBe MetadataId("started")
        }

        test("a spoken name prefers what is called the same") {
            val server = createServer()
            val catalog = AudioCatalog(server.client())
            server.bodies["/api/search"] = {
                json.encodeToString(SearchResponse(music = MusicResults(listOf(artist), listOf(album), tracks)))
            }
            catalog.selectBySearch("artist") shouldBe AudioSelection.Tracks(tracks, isShuffled = true)
            catalog.selectBySearch(" ALBUM ") shouldBe AudioSelection.Tracks(tracks)
            catalog.selectBySearch("B") shouldBe AudioSelection.Tracks(tracks, startIndex = 1)
            catalog.selectBySearch("something else") shouldBe AudioSelection.Tracks(tracks)
            catalog.search("a").map { it.id } shouldContainExactly
                listOf("artist/artist", "album/album", "album/album/link-a", "album/album/link-b")
        }

        test("without a name the book goes on") {
            val catalog = AudioCatalog(createServer().client())
            (catalog.selectBySearch("") as AudioSelection.Book).book.book.id shouldBe MetadataId("started")
        }

        test("without a name an album of any library is played when there is nothing else") {
            val server = createServer()
            server.libraries = listOf(music, Library(LibraryId("more"), MediaKind.MUSIC, "More"), books)
            server.bodies["/api/audiobooks/library/books"] = { json.encodeToString(AudiobooksResponse(listOf(book("new")))) }
            server.bodies["/api/music/playlists"] = { "[]" }
            server.bodies["/api/music/library/music/albums"] = { json.encodeToString(MusicAlbumsResponse(emptyList(), total = 0)) }
            server.bodies["/api/music/library/more/albums"] = { json.encodeToString(MusicAlbumsResponse(listOf(album), total = 1)) }
            AudioCatalog(server.client()).selectBySearch("") shouldBe AudioSelection.Tracks(tracks)
        }

        test("ids of other apps can't lead anywhere else") {
            val server = createServer()
            val catalog = AudioCatalog(server.client())
            listOf("", "album", "album/..", "album/../../users", "album/a/b/c", "other/album").forEach {
                catalog.getChildren(it).shouldBeEmpty()
                catalog.select(it).shouldBeNull()
                catalog.getItem(it).shouldBeNull()
            }
            // The client loads the libraries by itself.
            server.requests.filter { it.url.encodedPath != "/api/library" }.shouldBeEmpty()
        }
    })
