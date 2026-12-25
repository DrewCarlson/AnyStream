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
package anystream.music

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicAlbumsResponse
import anystream.models.api.MusicArtist
import anystream.models.api.MusicArtistResponse
import anystream.models.api.MusicListensResponse
import anystream.models.api.MusicMixResponse
import anystream.models.api.MusicTrack
import anystream.presentation.music.ArtistScreenPresenter
import anystream.presentation.music.MusicDetailsProps
import anystream.screens.ArtistScreen
import anystream.screens.MusicLibraryScreen
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MusicListensTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val player = MusicPlayer(server.client)
    private var composition: Composition? = null

    private val album = MusicAlbum(MetadataId("album"), "Album", MetadataId("artist"), "Artist")
    private val tracks = listOf("A", "B").map {
        MusicTrack(MetadataId(it), it, "Artist", album.id, album.title, mediaLinkId = MediaLinkId("file-$it"))
    }

    @AfterTest
    fun cleanUp() {
        player.stop()
        composition?.dispose()
        root.remove()
    }

    private fun show(content: @Composable () -> Unit) {
        composition = renderComposable(root) {
            FakeApp(server.client, FakeRouter()) { CompositionLocalProvider(LocalMusicPlayer provides player, content) }
        }
    }

    @Test
    fun aLibraryStartsWithWhatWasPlayed() =
        runTest {
            server.bodies["/api/music/library/listened/albums"] = json.encodeToString(MusicAlbumsResponse(listOf(album), 1))
            server.bodies["/api/music/library/listened/listens"] =
                json.encodeToString(MusicListensResponse(recentAlbums = listOf(album), topTracks = tracks))
            show { MusicLibraryScreen(Library(LibraryId("listened"), MediaKind.MUSIC, "Music")) }
            waitUntil { root.all(".as-listen-shelves h2").isNotEmpty() }
            assertEquals(
                listOf("Recently played", "Most played tracks", "All albums"),
                root.all(".as-listen-shelves h2").map { it.textContent },
            )
            root.all("[aria-label='Play B']").single().click()
            assertEquals("B", player.queue?.current?.title)
        }

    @Test
    fun anArtistPlaysAMix() =
        runTest {
            val artist = MusicArtistResponse(MusicArtist(album.artistId, album.artist, 1), listOf(album))
            server.bodies["/api/music/artists/artist"] = json.encodeToString(artist)
            val presenter = ArtistScreenPresenter(server.client)
            show { ArtistScreen(presenter.model(MusicDetailsProps(album.artistId))) }

            fun button() = root.all("button").firstOrNull { "Play mix" in it.textContent.orEmpty() }
            waitUntil { button() != null }
            button()!!.click()
            waitUntil { "Couldn't create a mix" in root.textContent.orEmpty() }
            assertTrue("Couldn't create a mix" in root.textContent.orEmpty())

            server.bodies["/api/music/mix"] = json.encodeToString(MusicMixResponse(tracks))
            waitUntil { button()?.hasAttribute("disabled") == false }
            button()!!.click()
            waitUntil { player.queue != null }
            assertEquals(listOf("A", "B"), player.queue?.tracks?.map { it.title })
        }
}
