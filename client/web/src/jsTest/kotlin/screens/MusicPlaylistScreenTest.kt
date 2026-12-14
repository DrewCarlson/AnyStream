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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserListId
import anystream.models.api.AddToPlaylistResponse
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicAlbumResponse
import anystream.models.api.MusicPlaylistResponse
import anystream.models.api.MusicTrack
import anystream.models.api.Playlist
import anystream.music.LocalMusicPlayer
import anystream.music.MusicPlayer
import anystream.presentation.music.AlbumScreenPresenter
import anystream.presentation.music.MusicDetailsProps
import anystream.presentation.music.MusicPlaylistScreenPresenter
import anystream.presentation.music.MusicPlaylistScreenProps
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class MusicPlaylistScreenTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val player = MusicPlayer(server.client)
    private var composition: Composition? = null

    private val list = Playlist(UserListId("list"), "Road trip", 3)
    private val album = MusicAlbum(MetadataId("album"), "Album", MetadataId("artist"), "Artist")
    private val tracks = listOf("A", "B", "C").map {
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

    private fun titles() = root.all(".as-music-item .as-music-title").map { it.textContent }

    private suspend fun choose(
        name: String,
        option: String,
    ) {
        root.all("[aria-label='More options for $name']").single().click()
        waitUntil { root.all("[role=menuitem]").isNotEmpty() }
        root.all("[role=menuitem]").first { it.textContent == option }.click()
    }

    @Test
    fun aMovedTrackKeepsTheFocus() =
        runTest {
            fun playlistIs(tracks: List<MusicTrack>) {
                server.bodies["/api/music/playlists/list"] = json.encodeToString(MusicPlaylistResponse(list, tracks))
            }
            playlistIs(tracks)
            val presenter = MusicPlaylistScreenPresenter(server.client)
            show { MusicPlaylistScreen(presenter.model(MusicPlaylistScreenProps(list.id))) }
            waitUntil { titles().size == 3 }
            settle()

            playlistIs(listOf(tracks[0], tracks[2], tracks[1]))
            choose("C", "Move up")
            waitUntil { titles() == listOf("A", "C", "B") }
            settle()
            assertEquals(listOf<String?>("A", "C", "B"), titles())
            assertEquals("More options for C", document.activeElement?.getAttribute("aria-label"))
            assertEquals(listOf("""{"before":"B"}"""), server.changes)
        }

    @Test
    fun aTrackIsAddedFromItsAlbum() =
        runTest {
            val path = "/api/music/playlists/list/items/B"
            server.bodies["/api/music/albums/album"] = json.encodeToString(MusicAlbumResponse(album, tracks))
            server.bodies["/api/music/playlists"] = json.encodeToString(listOf(list))
            server.results[path] = json.encodeToString(AddToPlaylistResponse(1))
            val presenter = AlbumScreenPresenter(server.client)
            show { AlbumScreen(presenter.model(MusicDetailsProps(album.id))) }
            waitUntil { titles().size == 3 }
            choose("B", "Add to playlist")
            waitUntil { root.all(".as-playlist-choice").isNotEmpty() }
            root.all(".as-playlist-choice").first().click()
            waitUntil { "Added to Road trip" in root.textContent.orEmpty() }
            assertEquals(1, server.requests.count { it == "PUT $path" })
            assertEquals(true, "Added to Road trip" in root.textContent.orEmpty())
        }
}
