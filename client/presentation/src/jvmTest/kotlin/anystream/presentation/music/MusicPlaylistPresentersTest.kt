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
import anystream.client.util.FeedbackLevel
import anystream.models.MetadataId
import anystream.models.UserListId
import anystream.models.api.AddToPlaylistResponse
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicAlbumResponse
import anystream.models.api.MusicPlaylistResponse
import anystream.models.api.MusicTrack
import anystream.models.api.Playlist
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.media.PlaylistEdit
import anystream.presentation.playlist.PlaylistPickerModel
import anystream.presentation.playlist.PlaylistsScreenModel
import anystream.presentation.playlist.PlaylistsScreenProps
import anystream.presentation.present
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

private const val LISTS = "/api/music/playlists"
private const val PATH = "$LISTS/list"

private val id = UserListId("list")

private fun FakeServer.playlistIs(vararg tracks: String) {
    bodies[PATH] = {
        json.encodeToString(MusicPlaylistResponse(Playlist(id, "List", tracks.size), tracks.map(::track)))
    }
}

private fun FakeServer.openPlaylist(
    onDeleted: () -> Unit = {},
    block: suspend (StateFlow<Any>) -> Unit,
) {
    val presenter = MusicPlaylistScreenPresenter(client())
    present({ presenter.model(MusicPlaylistScreenProps(id, onDeleted = onDeleted)) }, block)
}

private val MusicPlaylistScreenModel.playlist: MusicPlaylistResponse?
    get() = (state as? MusicState.Loaded)?.content

private fun MusicPlaylistScreenModel.ids() = playlist?.tracks?.map { it.id.value }

class MusicPlaylistPresentersTest :
    FunSpec({
        test("tracks are moved and removed at once, and sent in the same order") {
            val server = FakeServer()
            server.playlistIs("a", "b", "c")
            val answer = CompletableDeferred<String>()
            server.bodies["$PATH/items/c/position"] = { answer.await() }
            server.bodies["$PATH/items/b"] = { "" }
            server.openPlaylist { models ->
                val loaded = models.awaitModel<MusicPlaylistScreenModel> { it.ids() == listOf("a", "b", "c") }
                loaded.onEdit(MetadataId("c"), PlaylistEdit.MOVE_TO_TOP)
                val moved = models.awaitModel<MusicPlaylistScreenModel> { it.ids() == listOf("c", "a", "b") }
                moved.onEdit(MetadataId("b"), PlaylistEdit.REMOVE)
                models
                    .awaitModel<MusicPlaylistScreenModel> { it.ids() == listOf("c", "a") }
                    .playlist
                    ?.playlist
                    ?.size shouldBe 2

                server.playlistIs("c", "a", "new")
                answer.complete("")
                models.awaitModel<MusicPlaylistScreenModel> { it.ids() == listOf("c", "a", "new") }
            }
            server.requests
                .filter { it.method != HttpMethod.Get }
                .map { "${it.method.value} ${it.url.encodedPath} ${(it.body as? TextContent)?.text.orEmpty()}".trim() }
                .shouldContainExactly(
                    """PUT $PATH/items/c/position {"before":"a"}""",
                    "DELETE $PATH/items/b",
                )
        }

        test("a change that failed is undone with a message") {
            val server = FakeServer()
            server.playlistIs("a", "b")
            server.openPlaylist { models ->
                models
                    .awaitModel<MusicPlaylistScreenModel> { it.ids() != null }
                    .onEdit(MetadataId("a"), PlaylistEdit.MOVE_DOWN)
                val failed = models.awaitModel<MusicPlaylistScreenModel> { it.message != null }
                failed.message shouldBe "Couldn't update the playlist."
                failed.ids() shouldBe listOf("a", "b")
                failed.onMessageShown()
                models.awaitModel<MusicPlaylistScreenModel> { it.message == null }
            }
        }

        test("a playlist is only left once it was deleted, and tells when it is gone") {
            val server = FakeServer()
            server.playlistIs("a")
            val deleted = CompletableDeferred<Unit>()
            server.openPlaylist(onDeleted = { deleted.complete(Unit) }) { models ->
                val shown = models.awaitModel<MusicPlaylistScreenModel> { it.ids() != null }
                server.statuses[PATH] = HttpStatusCode.InternalServerError
                shown.onDelete()
                models.awaitModel<MusicPlaylistScreenModel> { it.message == "Couldn't delete the playlist." }
                deleted.isCompleted shouldBe false
                server.statuses.remove(PATH)
                shown.onDelete()
                withTimeout(5.seconds) { deleted.await() }
            }
            server.missing += PATH
            server.openPlaylist { models -> models.awaitModel<MusicPlaylistScreenModel> { it.state == MusicState.NotFound } }
        }

        test("playlists of music are listed apart from those of videos") {
            val server = FakeServer()
            server.bodies[LISTS] = { json.encodeToString(listOf(Playlist(id, "Road trip", 3))) }
            val presenter = MusicPlaylistsScreenPresenter(server.client())
            present({ presenter.model(PlaylistsScreenProps()) }) { models ->
                val loaded = models.awaitModel<MusicPlaylistsScreenModel> { it.playlists is PlaylistsScreenModel.Loaded }
                (loaded.playlists as PlaylistsScreenModel.Loaded).playlists.map(Playlist::name) shouldBe listOf("Road trip")
            }
        }

        test("an album is added to a playlist that is chosen or created") {
            val server = FakeServer()
            val list = Playlist(id, "List", 1)
            val album = MusicAlbum(MetadataId("album"), "Album", MetadataId("artist"), "Artist")
            server.bodies["/api/music/albums/album"] = { json.encodeToString(MusicAlbumResponse(album, listOf(track("a")))) }
            server.bodies[LISTS] = { json.encodeToString(listOf(list)) }
            var added = 12
            server.bodies["$PATH/items/album"] = { json.encodeToString(AddToPlaylistResponse(added)) }
            val presenter = AlbumScreenPresenter(server.client())
            present({ presenter.model(MusicDetailsProps(album.id)) }) { models ->
                suspend fun choose(select: (PlaylistPickerModel) -> Unit): Pair<String?, FeedbackLevel?> {
                    models.awaitModel<AlbumScreenModel> { it.adding.feedback == null }.adding.onAdd(album.id)
                    val open = models.awaitModel<AlbumScreenModel> { it.adding.picker?.playlists != null }
                    select(open.adding.picker.shouldNotBeNull())
                    val done = models.awaitModel<AlbumScreenModel> { it.adding.feedback != null }.adding
                    done.picker.shouldBeNull()
                    done.onFeedbackShown()
                    return done.feedback?.title to done.feedback?.level
                }
                choose { it.onSelect(list) } shouldBe ("Added 12 tracks to List" to FeedbackLevel.Success)
                added = 0
                choose { it.onSelect(list) } shouldBe ("Everything is already in List" to FeedbackLevel.Info)
                added = 1
                choose { picker ->
                    server.bodies[LISTS] = { json.encodeToString(Playlist(id, "New", 0)) }
                    picker.onCreate("New")
                } shouldBe ("Added to New" to FeedbackLevel.Success)
            }
        }

        test("the summary of a playlist tells how long it plays") {
            fun summary(vararg tracks: MusicTrack) = MusicPlaylistResponse(Playlist(id, "List", tracks.size), tracks.toList()).summary()
            summary() shouldBe "0 tracks"
            summary(track("a").copy(duration = 180.seconds)) shouldBe "1 track · 3 min"
            summary(track("a").copy(duration = 180.seconds), track("b").copy(duration = 60.seconds)) shouldBe "2 tracks · 4 min"
        }
    })
