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
package anystream.presentation.playlist

import anystream.client.json
import anystream.client.util.FeedbackLevel
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserListId
import anystream.models.UserMediaState
import anystream.models.api.AddToPlaylistResponse
import anystream.models.api.Playlist
import anystream.models.api.PlaylistEpisode
import anystream.models.api.PlaylistItem
import anystream.models.api.PlaylistResponse
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.changes
import anystream.presentation.core.LastLoaded
import anystream.presentation.details
import anystream.presentation.media.MediaCardAction
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.media.MediaScreenPresenter
import anystream.presentation.media.MediaScreenProps
import anystream.presentation.media.PlaylistEdit
import anystream.presentation.player.AdjacentEpisodes
import anystream.presentation.player.PlayNext
import anystream.presentation.player.findAdjacentTitles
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val id = UserListId("list")
private const val PATH = "/api/playlists/list"

/** @param file null while there is none. */
private fun item(
    name: String,
    file: String? = "file-$name",
) = PlaylistItem(MetadataId(name), name, mediaLinkId = file?.let(::MediaLinkId))

private fun playlist(
    vararg items: PlaylistItem,
    states: Map<MetadataId, UserMediaState> = items.associate { it.metadataId to UserMediaState() },
) = PlaylistResponse(Playlist(id, "List", items.size), items.toList(), states)

private fun FakeServer.playlistIs(vararg names: String) {
    bodies[PATH] = { json.encodeToString(playlist(*names.map { item(it) }.toTypedArray())) }
}

private fun FakeServer.sentChanges() =
    requests.filter { it.method != HttpMethod.Get }.map { request ->
        "${request.method.value} ${request.url.encodedPath.removePrefix(PATH)} ${(request.body as? TextContent)?.text.orEmpty()}".trim()
    }

private fun PlaylistScreenModel.Loaded.names() = cards.map { it.title }

private fun PlaylistScreenModel.Loaded.edit(
    name: String,
    edit: PlaylistEdit,
) = onEdit(MediaCardAction.EditPlaylist(MetadataId(name), edit))

private suspend fun FakeServer.openPlaylist(
    lastLoaded: LastLoaded = LastLoaded(),
    onDeleted: () -> Unit = {},
    block: suspend (StateFlow<Any>) -> Unit,
) {
    val client = client()
    val presenter = PlaylistScreenPresenter(client)
    val props = PlaylistScreenProps(id, changes(client), lastLoaded, onDeleted)
    present({ presenter.model(props) }, block)
}

class PlaylistPresentersTest :
    FunSpec({
        test("titles are moved at once and sent in the same order") {
            val server = FakeServer()
            server.playlistIs("a", "b", "c", "d")
            val answer = CompletableDeferred<String>()
            server.bodies["$PATH/items/d/position"] = { answer.await() }
            server.bodies["$PATH/items/a/position"] = { "" }
            server.bodies["$PATH/items/b"] = { "" }
            server.openPlaylist { models ->
                val loaded = models.awaitModel<PlaylistScreenModel.Loaded>()
                loaded.edit("d", PlaylistEdit.MOVE_UP)
                models.awaitModel<PlaylistScreenModel.Loaded> { it.names() == listOf("a", "b", "d", "c") }.edit("d", PlaylistEdit.MOVE_UP)
                val moved = models.awaitModel<PlaylistScreenModel.Loaded> { it.names() == listOf("a", "d", "b", "c") }
                moved.edit("a", PlaylistEdit.MOVE_TO_END)
                // Loading in between doesn't bring the old order back.
                moved.onRefresh()
                delay(100.milliseconds)
                models.awaitModel<PlaylistScreenModel.Loaded>().names() shouldBe listOf("d", "b", "c", "a")
                models.awaitModel<PlaylistScreenModel.Loaded>().edit("b", PlaylistEdit.REMOVE)
                models.awaitModel<PlaylistScreenModel.Loaded> { it.names() == listOf("d", "c", "a") }

                server.playlistIs("d", "c", "a", "new")
                answer.complete("")
                models.awaitModel<PlaylistScreenModel.Loaded> { it.names() == listOf("d", "c", "a", "new") }
            }
            server.sentChanges() shouldContainExactly listOf(
                """PUT /items/d/position {"before":"c"}""",
                """PUT /items/d/position {"before":"b"}""",
                """PUT /items/a/position {"before":null}""",
                "DELETE /items/b",
            )
        }

        test("a change that failed is undone with a message") {
            val server = FakeServer()
            server.playlistIs("a", "b")
            server.openPlaylist { models ->
                models.awaitModel<PlaylistScreenModel.Loaded>().edit("a", PlaylistEdit.MOVE_DOWN)
                val failed = models.awaitModel<PlaylistScreenModel.Loaded> { it.message != null }
                failed.message shouldBe "Couldn't change the playlist."
                failed.names() shouldBe listOf("a", "b")
                failed.onMessageShown()
                server.statuses[PATH] = HttpStatusCode.InternalServerError
                models.awaitModel<PlaylistScreenModel.Loaded> { it.message == null }.onRename("Other")
                models.awaitModel<PlaylistScreenModel.Loaded> { it.message != null }.name shouldBe "List"
            }
        }

        test("the ends of a playlist can't be moved further") {
            val server = FakeServer()
            server.playlistIs("a", "b", "c")
            server.openPlaylist { models ->
                val cards = models.awaitModel<PlaylistScreenModel.Loaded>().cards
                cards.map { card -> card.actions.filterIsInstance<MediaCardAction.EditPlaylist>().map { it.edit } } shouldBe listOf(
                    listOf(PlaylistEdit.MOVE_DOWN, PlaylistEdit.MOVE_TO_END, PlaylistEdit.REMOVE),
                    listOf(PlaylistEdit.MOVE_UP, PlaylistEdit.MOVE_DOWN, PlaylistEdit.REMOVE),
                    listOf(PlaylistEdit.MOVE_UP, PlaylistEdit.MOVE_TO_TOP, PlaylistEdit.REMOVE),
                )
            }
        }

        test("playing continues with the first title that has a file and wasn't watched") {
            val server = FakeServer()
            val watched = UserMediaState(watchedAt = Instant.fromEpochSeconds(1))
            val items = arrayOf(item("watched"), item("missing", file = null), item("started"), item("new"))
            var states = items.associate { it.metadataId to UserMediaState() } +
                mapOf(MetadataId("watched") to watched, MetadataId("started") to UserMediaState(progress = 0.5f))
            server.bodies[PATH] = { json.encodeToString(playlist(*items, states = states)) }
            server.openPlaylist { models ->
                val loaded = models.awaitModel<PlaylistScreenModel.Loaded>()
                loaded.play?.run { mediaLinkId.value to label } shouldBe ("file-started" to "Resume")
                loaded.names() shouldBe listOf("watched", "missing", "started", "new")

                states = items.associate { it.metadataId to watched }
                loaded.onRefresh()
                models
                    .awaitModel<PlaylistScreenModel.Loaded> { it.play?.label == "Play" }
                    .play
                    ?.mediaLinkId
                    ?.value shouldBe "file-watched"
            }
        }

        test("a playlist stays open without a connection, and tells when it is gone") {
            val server = FakeServer()
            val lastLoaded = LastLoaded()
            server.openPlaylist { models ->
                val failed = models.awaitModel<PlaylistScreenModel.LoadingFailed>()
                server.playlistIs("a")
                failed.onRetry()
                models.awaitModel<PlaylistScreenModel.Loaded>()
            }
            server.playlistIs("a")
            server.openPlaylist(lastLoaded) { it.awaitModel<PlaylistScreenModel.Loaded>() }
            server.bodies.remove(PATH)
            server.openPlaylist(lastLoaded) { models ->
                delay(100.milliseconds)
                models.awaitModel<PlaylistScreenModel>().let { it is PlaylistScreenModel.Loaded } shouldBe true
            }
            server.missing += PATH
            server.openPlaylist(lastLoaded) { it.awaitModel<PlaylistScreenModel.NotFound>() }
        }

        test("a playlist is only left once it was deleted") {
            val server = FakeServer()
            server.playlistIs("a")
            val deleted = CompletableDeferred<Unit>()
            server.openPlaylist(onDeleted = { deleted.complete(Unit) }) { models ->
                val shown = models.awaitModel<PlaylistScreenModel.Loaded>()
                server.statuses[PATH] = HttpStatusCode.InternalServerError
                shown.onDelete()
                models.awaitModel<PlaylistScreenModel.Loaded> { it.message != null }
                deleted.isCompleted shouldBe false
                server.statuses.remove(PATH)
                shown.onDelete()
                withTimeout(5.seconds) { deleted.await() }
            }
        }

        test("a new playlist is listed at once") {
            val server = FakeServer()
            server.bodies["/api/playlists"] = { "[]" }
            val presenter = PlaylistsScreenPresenter(server.client())
            present({ presenter.model(PlaylistsScreenProps()) }) { models ->
                val loaded = models.awaitModel<PlaylistsScreenModel.Loaded>()
                server.bodies["/api/playlists"] = { json.encodeToString(Playlist(id, "New", 0)) }
                loaded.onCreate("New")
                models.awaitModel<PlaylistsScreenModel.Loaded> { it.playlists.map(Playlist::name) == listOf("New") }
                server.bodies.remove("/api/playlists")
                loaded.onCreate("Other")
                models.awaitModel<PlaylistsScreenModel.Loaded> { it.message == "Couldn't create Other." }.playlists.size shouldBe 1
            }
        }

        test("older servers have no playlists") {
            val server = FakeServer()
            server.bodies["/api/playlists"] = { "<!doctype html><html></html>" }
            server.contentTypes["/api/playlists"] = "text/html"
            val presenter = PlaylistsScreenPresenter(server.client())
            present({ presenter.model(PlaylistsScreenProps()) }) { models ->
                models.awaitModel<PlaylistsScreenModel.LoadingFailed>().message shouldBe "This server doesn't support playlists yet."
            }
        }

        test("a title is added to a playlist that is chosen or created") {
            val server = FakeServer()
            val list = Playlist(id, "List", 1)
            server.bodies["/api/media/a"] = { details("a") }
            server.bodies["/api/playlists"] = { json.encodeToString(listOf(list)) }
            var added = 3
            server.bodies["$PATH/items/a"] = { json.encodeToString(AddToPlaylistResponse(added)) }
            val client = server.client()
            val presenter = MediaScreenPresenter(client)
            val props = MediaScreenProps(MetadataId("a"), server.changes(client))
            present({ presenter.model(props) }) { models ->
                suspend fun choose(select: (PlaylistPickerModel) -> Unit): Pair<String?, FeedbackLevel?> {
                    models.awaitModel<MediaScreenModel.Loaded> { it.feedback == null }.onAddToPlaylist()
                    val open = models.awaitModel<MediaScreenModel.Loaded> { it.playlistPicker?.playlists != null }
                    select(open.playlistPicker.shouldNotBeNull())
                    val done = models.awaitModel<MediaScreenModel.Loaded> { it.feedback != null }
                    done.playlistPicker.shouldBeNull()
                    done.onFeedbackShown()
                    return done.feedback?.title to done.feedback?.level
                }
                choose { it.onSelect(list) } shouldBe ("Added 3 episodes to List" to FeedbackLevel.Success)
                added = 0
                choose { it.onSelect(list) } shouldBe ("Nothing new to add to List" to FeedbackLevel.Info)
                added = 1
                choose { picker ->
                    server.bodies["/api/playlists"] = { json.encodeToString(Playlist(id, "New", 0)) }
                    picker.onCreate("New")
                } shouldBe ("Added to New" to FeedbackLevel.Success)
                server.bodies["/api/playlists"] = { json.encodeToString(listOf(list)) }
                server.bodies.remove("$PATH/items/a")
                choose { it.onSelect(list) } shouldBe ("Couldn't add to List" to FeedbackLevel.Error)
            }
        }

        test("a playlist goes on with the next title that has a file") {
            val server = FakeServer()
            val pilot = PlaylistEpisode(MetadataId("show"), "Show", 1, 1)
            val episode = PlaylistItem(MetadataId("e1"), "Pilot", pilot, mediaLinkId = MediaLinkId("double"))
            server.bodies[PATH] = {
                json.encodeToString(
                    playlist(item("a"), item("missing", file = null), episode, item("b"), item("e2", file = "double"), item("c")),
                )
            }
            val playlists = server.client().playlists

            suspend fun around(
                file: String,
                title: String? = null,
            ) = playlists
                .findAdjacentTitles(id, MediaLinkId(file), title?.let(::MetadataId))
                .let { (previous, next) -> previous?.mediaLinkId?.value to next?.mediaLinkId?.value }

            around("file-a") shouldBe (null to "double")
            // The second episode of the file was played with the first one.
            around("double") shouldBe ("file-a" to "file-b")
            around("file-b") shouldBe ("double" to "file-c")
            around("file-c") shouldBe ("file-b" to null)
            around("other-version", title = "b") shouldBe ("double" to "file-c")
            around("removed", title = "removed") shouldBe (null to null)
            playlists.findAdjacentTitles(id, MediaLinkId("file-a"), null).next?.copy(card = null) shouldBe
                PlayNext(MediaLinkId("double"), "Show · S1 E1 · Pilot", kind = "title")
            server.bodies.remove(PATH)
            playlists.findAdjacentTitles(id, MediaLinkId("file-a"), null) shouldBe AdjacentEpisodes()
        }

        test("what was around a title is kept as long as it is in the playlist") {
            val server = FakeServer()
            val playlists = server.client().playlists
            val known = AdjacentEpisodes(
                previous = PlayNext(MediaLinkId("file-a"), "a", kind = "title"),
                next = PlayNext(MediaLinkId("file-c"), "c", kind = "title"),
            )

            suspend fun reload() = playlists.findAdjacentTitles(id, MediaLinkId("file-b"), MetadataId("b"), known)
            reload().run { copy(next = next?.copy(card = null)) } shouldBe known
            server.bodies[PATH] = { json.encodeToString(playlist(item("a"), item("b"), item("d"), item("c"))) }
            reload().next?.mediaLinkId shouldBe MediaLinkId("file-d")
            server.bodies[PATH] = { json.encodeToString(playlist(item("d"), item("c"))) }
            reload() shouldBe AdjacentEpisodes(next = known.next)
            server.missing += PATH
            reload() shouldBe AdjacentEpisodes()
        }
    })
