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
package anystream.presentation.collection

import anystream.client.json
import anystream.models.AverageRating
import anystream.models.CollectionId
import anystream.models.CollectionType
import anystream.models.LibraryId
import anystream.models.MediaCollection
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.PersonalRating
import anystream.models.UserListId
import anystream.models.UserMediaState
import anystream.models.api.CollectionItem
import anystream.models.api.CollectionResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.Playlist
import anystream.models.api.PlaylistItem
import anystream.models.api.PlaylistResponse
import anystream.models.api.TvShowResponse
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.changes
import anystream.presentation.core.LastLoaded
import anystream.presentation.details
import anystream.presentation.library.Paging
import anystream.presentation.media.MediaCardAction
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.media.MediaScreenPresenter
import anystream.presentation.media.MediaScreenProps
import anystream.presentation.media.PlaylistEdit
import anystream.presentation.present
import anystream.presentation.show
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val id = CollectionId("best")
private const val PATH = "/api/collections/best"

private fun FakeServer.collectionIs(
    vararg names: String,
    total: Int = names.size,
    type: CollectionType = CollectionType.CUSTOM,
) {
    bodies[PATH] = {
        json.encodeToString(
            CollectionResponse(
                collection = MediaCollection(id, "Best", type),
                items = names.map { CollectionItem(tvShow = show(it)) },
                total = total,
                userStates = names.associate { MetadataId(it) to UserMediaState(unwatchedCount = 1) },
            ),
        )
    }
}

private fun FakeServer.sentChanges() =
    requests.filter { it.method != HttpMethod.Get }.map { request ->
        "${request.method.value} ${request.url.encodedPath.removePrefix(PATH)} ${(request.body as? TextContent)?.text.orEmpty()}".trim()
    }

private fun CollectionScreenModel.Loaded.ids() = cards.map { it.metadataId.value }

private fun CollectionScreenModel.Loaded.edit(
    name: String,
    edit: PlaylistEdit,
) = onEdit(MediaCardAction.EditPlaylist(MetadataId(name), edit))

private suspend fun FakeServer.openCollection(
    permissions: Set<Permission> = setOf(Permission.ManageCollection),
    lastLoaded: LastLoaded = LastLoaded(),
    onPlay: (MediaLinkId, UserListId) -> Unit = { _, _ -> },
    onDeleted: () -> Unit = {},
    block: suspend (StateFlow<Any>) -> Unit,
) {
    val client = client()
    session.writePermissions(permissions)
    val presenter = CollectionScreenPresenter(client)
    val props = CollectionScreenProps(id, changes(client), lastLoaded, onPlay, onDeleted)
    present({ presenter.model(props) }, block)
}

class CollectionPresentersTest :
    FunSpec({
        test("titles are ordered at once and sent in the same order") {
            val server = FakeServer()
            server.collectionIs("a", "b", "c")
            val answer = CompletableDeferred<String>()
            server.bodies["$PATH/items/c/position"] = { answer.await() }
            server.bodies["$PATH/items/a/position"] = { "" }
            server.bodies["$PATH/items/b"] = { "" }
            server.openCollection { models ->
                val loaded = models.awaitModel<CollectionScreenModel.Loaded>()
                loaded.edit("c", PlaylistEdit.MOVE_TO_TOP)
                models.awaitModel<CollectionScreenModel.Loaded> { it.ids() == listOf("c", "a", "b") }.edit("a", PlaylistEdit.MOVE_TO_END)
                models.awaitModel<CollectionScreenModel.Loaded> { it.ids() == listOf("c", "b", "a") }.edit("b", PlaylistEdit.REMOVE)
                val edited = models.awaitModel<CollectionScreenModel.Loaded> { it.ids() == listOf("c", "a") }
                edited.total shouldBe 2
                // Loading in between doesn't bring the old order back.
                edited.onRefresh()
                delay(100.milliseconds)
                models.awaitModel<CollectionScreenModel.Loaded>().ids() shouldBe listOf("c", "a")
                server.collectionIs("c", "a", "new")
                answer.complete("")
                models.awaitModel<CollectionScreenModel.Loaded> { it.ids() == listOf("c", "a", "new") }
            }
            server.sentChanges() shouldContainExactly listOf(
                """PUT /items/c/position {"before":"a"}""",
                """PUT /items/a/position {"before":null}""",
                "DELETE /items/b",
            )
        }

        test("only what was loaded can be ordered") {
            val server = FakeServer()
            server.collectionIs("a", "b", total = 5)
            server.bodies["$PATH/items/b/position"] = { "" }
            server.openCollection { models ->
                val loaded = models.awaitModel<CollectionScreenModel.Loaded>()
                loaded.paging shouldBe Paging.READY
                loaded.cards
                    .last()
                    .actions
                    .filterIsInstance<MediaCardAction.EditPlaylist>()
                    .map { it.label } shouldBe listOf("Move up", "Move to bottom", "Remove from collection")
                loaded.edit("b", PlaylistEdit.MOVE_DOWN)
                server.sentChanges().shouldBeEmpty()

                server.collectionIs("c", "b", "d", total = 5)
                loaded.onLoadMore()
                loaded.onLoadMore()
                models.awaitModel<CollectionScreenModel.Loaded> { it.ids() == listOf("a", "b", "c", "d") }
                val offsets = server.requests.mapNotNull { it.url.parameters["offset"] }
                offsets shouldBe listOf("0", "2")

                server.bodies.remove(PATH)
                models.awaitModel<CollectionScreenModel.Loaded> { it.paging == Paging.READY }.onLoadMore()
                val failed = models.awaitModel<CollectionScreenModel.Loaded> { it.paging == Paging.FAILED }
                // A server that has nothing more ends it.
                server.collectionIs(total = 5)
                failed.onLoadMore()
                models.awaitModel<CollectionScreenModel.Loaded> { it.paging == Paging.COMPLETE }.ids() shouldBe listOf("a", "b", "c", "d")
            }
        }

        test("only managers change collections, and nobody those of the provider") {
            suspend fun editable(
                type: CollectionType,
                permissions: Set<Permission>,
            ): Pair<Boolean, Boolean> {
                val server = FakeServer()
                server.collectionIs("a", type = type)
                var result: Pair<Boolean, Boolean>? = null
                server.openCollection(permissions) { models ->
                    val loaded = models.awaitModel<CollectionScreenModel.Loaded>()
                    delay(50.milliseconds)
                    result = loaded.canEdit to loaded.cards
                        .single()
                        .actions
                        .any { it is MediaCardAction.EditPlaylist }
                }
                return result.shouldNotBeNull()
            }
            val manager = setOf(Permission.ManageCollection)
            editable(CollectionType.CUSTOM, manager) shouldBe (true to true)
            editable(CollectionType.SMART, manager) shouldBe (true to false)
            editable(CollectionType.AUTOMATIC, manager) shouldBe (false to false)
            editable(CollectionType.CUSTOM, setOf(Permission.ViewCollection)) shouldBe (false to false)
        }

        test("playing starts at the first title that wasn't watched and has a file") {
            val server = FakeServer()
            server.collectionIs("a")
            val watched = UserMediaState(watchedAt = Instant.fromEpochSeconds(1))
            var items = listOf("watched", "missing", "next", "last")
            server.bodies["/api/playlists/best"] = {
                json.encodeToString(
                    PlaylistResponse(
                        playlist = Playlist(UserListId("best"), "Best", items.size),
                        items = items.map {
                            PlaylistItem(MetadataId(it), it, mediaLinkId = MediaLinkId("file-$it").takeIf { _ -> it != "missing" })
                        },
                        userStates = mapOf(MetadataId("watched") to watched),
                    ),
                )
            }
            val played = Channel<String>(Channel.UNLIMITED)
            server.openCollection(onPlay = { file, list -> played.trySend("$file of $list") }) { models ->
                models.awaitModel<CollectionScreenModel.Loaded>().onPlay()
                withTimeout(5.seconds) { played.receive() } shouldBe "file-next of best"
                items = listOf("missing", "watched")
                models.awaitModel<CollectionScreenModel.Loaded>().onPlay()
                withTimeout(5.seconds) { played.receive() } shouldBe "file-watched of best"
                items = listOf("missing")
                models.awaitModel<CollectionScreenModel.Loaded>().onPlay()
                models
                    .awaitModel<CollectionScreenModel.Loaded> { it.message == "There's nothing to play." }
                    .onMessageShown()
                server.bodies.remove("/api/playlists/best")
                models.awaitModel<CollectionScreenModel.Loaded> { it.message == null }.onPlay()
                models.awaitModel<CollectionScreenModel.Loaded> { it.message == "Couldn't play the collection." }
            }
        }

        test("a collection is renamed, stays without a connection and tells when it is gone") {
            val server = FakeServer()
            val lastLoaded = LastLoaded()
            server.openCollection(lastLoaded = lastLoaded) { models ->
                val failed = models.awaitModel<CollectionScreenModel.LoadingFailed>()
                server.collectionIs("a")
                failed.onRetry()
                models.awaitModel<CollectionScreenModel.Loaded>().onRename("Better", " ")
                models.awaitModel<CollectionScreenModel.Loaded> { it.collection.name == "Better" && it.collection.description == null }
                models.awaitModel<CollectionScreenModel.Loaded> { it.collection.name == "Best" }
            }
            server.sentChanges() shouldBe listOf("""PUT  {"name":"Better","description":null,"filter":null}""")
            server.bodies.remove(PATH)
            server.openCollection(lastLoaded = lastLoaded) { models ->
                delay(100.milliseconds)
                models.awaitModel<CollectionScreenModel>().let { it is CollectionScreenModel.Loaded } shouldBe true
            }
            server.missing += PATH
            server.openCollection(lastLoaded = lastLoaded) { it.awaitModel<CollectionScreenModel.NotFound>() }
        }

        test("a collection is only left once it was deleted") {
            val server = FakeServer()
            server.collectionIs("a")
            val deleted = CompletableDeferred<Unit>()
            server.openCollection(onDeleted = { deleted.complete(Unit) }) { models ->
                val shown = models.awaitModel<CollectionScreenModel.Loaded>()
                server.statuses[PATH] = HttpStatusCode.InternalServerError
                shown.onDelete()
                models.awaitModel<CollectionScreenModel.Loaded> { it.message == "Couldn't delete the collection." }
                deleted.isCompleted shouldBe false
                server.statuses.remove(PATH)
                shown.onDelete()
                withTimeout(5.seconds) { deleted.await() }
                models.awaitModel<CollectionScreenModel.NotFound>()
            }
        }

        test("the collections of a library, with those that managers create") {
            val server = FakeServer()
            val collection = MediaCollection(id, "Best", CollectionType.CUSTOM, size = 0)
            server.bodies["/api/collections"] = { "[]" }
            val presenter = CollectionsScreenPresenter(server.client())
            present({ presenter.model(CollectionsScreenProps(LibraryId("movies"))) }) { models ->
                models.awaitModel<CollectionsScreenModel.Loaded>().onCreate.shouldBeNull()
                server.session.writePermissions(setOf(Permission.ManageCollection))
                val onCreate = models.awaitModel<CollectionsScreenModel.Loaded> { it.onCreate != null }.onCreate.shouldNotBeNull()
                server.bodies["/api/collections"] = { json.encodeToString(collection) }
                onCreate("Best", "")
                models.awaitModel<CollectionsScreenModel.Loaded> { it.collections == listOf(collection) }
                server.bodies.remove("/api/collections")
                onCreate("Other", "")
                models.awaitModel<CollectionsScreenModel.Loaded> { it.message == "Couldn't create Other." }.collections.size shouldBe 1
            }
            server.requests
                .first { it.method == HttpMethod.Get && it.url.encodedPath == "/api/collections" }
                .url.parameters["libraryId"] shouldBe "movies"
        }

        test("older servers have no collections") {
            val server = FakeServer()
            server.bodies["/api/collections"] = { "<!doctype html><html></html>" }
            server.contentTypes["/api/collections"] = "text/html"
            val presenter = CollectionsScreenPresenter(server.client())
            present({ presenter.model(CollectionsScreenProps(LibraryId("movies"))) }) { models ->
                models.awaitModel<CollectionsScreenModel.LoadingFailed>().message shouldBe "Update your server to use collections."
            }
        }

        fun FakeServer.titleIs(
            rating: Int?,
            average: AverageRating? = null,
            vararg collections: MediaCollection,
        ) {
            bodies["/api/media/a"] = {
                json.encodeToString<MediaLookupResponse>(
                    TvShowResponse(
                        tvShow = show("a"),
                        seasons = emptyList(),
                        personalRating = PersonalRating(rating),
                        averageRating = average,
                        collections = collections.toList(),
                    ),
                )
            }
        }

        test("a rating is shown at once and undone when it can't be saved") {
            val server = FakeServer()
            server.titleIs(rating = null)
            server.bodies["/api/media/a/rating"] = { "" }
            val client = server.client()
            val presenter = MediaScreenPresenter(client)
            val props = MediaScreenProps(MetadataId("a"), server.changes(client))
            present({ presenter.model(props) }) { models ->
                val loaded = models.awaitModel<MediaScreenModel.Loaded>()
                loaded.personalRating shouldBe PersonalRating()
                loaded.onAddToCollection.shouldBeNull()
                loaded.details.averageRating.shouldBeNull()
                val average = AverageRating(6.5, count = 2)
                server.titleIs(rating = 8, average)
                loaded.onRate(8)
                // The average of everybody comes from the server.
                models.awaitModel<MediaScreenModel.Loaded> {
                    it.personalRating == PersonalRating(8) && it.details.averageRating == average
                }
                server.statuses["/api/media/a/rating"] = HttpStatusCode.InternalServerError
                loaded.onRate(null)
                models.awaitModel<MediaScreenModel.Loaded> { it.feedback?.title == "Couldn't save your rating" }.personalRating shouldBe
                    PersonalRating(8)
            }
            server.sentChanges() shouldBe listOf("""PUT /api/media/a/rating {"value":8}""", """PUT /api/media/a/rating {"value":null}""")
        }

        test("ratings are told in stars") {
            (1..10).map(PersonalRating::starsText) shouldBe listOf("0.5", "1", "1.5", "2", "2.5", "3", "3.5", "4", "4.5", "5")
            PersonalRating.describe(7) shouldBe "3.5 of 5 stars"
            listOf(1.0, 8.4, 8.0, 7.333, 10.0).map { AverageRating(it, 3).starsText } shouldBe listOf("0.5", "4.2", "4.0", "3.7", "5.0")
            AverageRating(8.0, 1).countText shouldBe "1 rating"
            AverageRating(8.0, 12).countText shouldBe "12 ratings"
        }

        test("a title of an older server can't be rated or collected") {
            val server = FakeServer()
            server.bodies["/api/media/a"] = { details("a") }
            val client = server.client()
            server.session.writePermissions(setOf(Permission.ManageCollection))
            val presenter = MediaScreenPresenter(client)
            present({ presenter.model(MediaScreenProps(MetadataId("a"), server.changes(client))) }) { models ->
                delay(50.milliseconds)
                val loaded = models.awaitModel<MediaScreenModel.Loaded>()
                loaded.personalRating.shouldBeNull()
                loaded.details.averageRating.shouldBeNull()
                loaded.details.hasLogo shouldBe false
                loaded.onAddToCollection.shouldBeNull()
            }
        }

        test("a title shows the collection that it was added to") {
            val server = FakeServer()
            val collection = MediaCollection(id, "Best", CollectionType.CUSTOM, size = 1)
            server.titleIs(rating = null)
            server.bodies["/api/collections"] = { json.encodeToString(listOf(collection)) }
            server.bodies["$PATH/items/a"] = { "" }
            val client = server.client()
            server.session.writePermissions(setOf(Permission.ManageCollection))
            val presenter = MediaScreenPresenter(client)
            present({ presenter.model(MediaScreenProps(MetadataId("a"), server.changes(client))) }) { models ->
                models.awaitModel<MediaScreenModel.Loaded> { it.onAddToCollection != null }.onAddToCollection!!()
                val picker = models
                    .awaitModel<MediaScreenModel.Loaded> { it.collectionPicker?.collections != null }
                    .collectionPicker
                    .shouldNotBeNull()
                server.titleIs(null, average = null, collection)
                picker.onSelect(collection)
                val added = models.awaitModel<MediaScreenModel.Loaded> { it.collections == listOf(collection) && it.feedback != null }
                added.collectionPicker.shouldBeNull()
                added.feedback?.title shouldBe "Added to Best"
            }
            server.sentChanges() shouldBe listOf("PUT /items/a")
        }
    })
