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
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.UserListId
import anystream.models.api.Playlist
import anystream.models.api.PlaylistItem
import anystream.models.api.PlaylistPeople
import anystream.models.api.PlaylistPerson
import anystream.models.api.PlaylistResponse
import anystream.models.api.PlaylistRight
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.changes
import anystream.presentation.media.MediaCardAction
import anystream.presentation.present
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

private const val PATH = "/api/playlists/list"

private fun FakeServer.openPlaylist(
    playlist: Playlist,
    onLeft: () -> Unit = {},
    block: suspend (StateFlow<Any>) -> Unit,
) {
    bodies[PATH] = { json.encodeToString(PlaylistResponse(playlist, listOf(PlaylistItem(MetadataId("a"), "a")))) }
    val client = client()
    val presenter = PlaylistScreenPresenter(client)
    val props = PlaylistScreenProps(playlist.id, changes(client), onDeleted = onLeft)
    present({ presenter.model(props) }, block)
}

class PlaylistSharingTest :
    FunSpec({
        val id = UserListId("list")

        test("a playlist that is only to be seen can't be changed, but left") {
            val server = FakeServer()
            server.bodies["$PATH/people/user"] = { "" }
            val left = CompletableDeferred<Unit>()
            server.openPlaylist(Playlist(id, "List", 1, ownerName = "Anna", canEdit = false), onLeft = { left.complete(Unit) }) { models ->
                val loaded = models.awaitModel<PlaylistScreenModel.Loaded>()
                loaded.cards
                    .single()
                    .actions
                    .filterIsInstance<MediaCardAction.EditPlaylist>()
                    .shouldBeEmpty()
                loaded.sharing.run { listOf(isOwn, canEdit, label) } shouldBe listOf(false, false, "From Anna")
                loaded.sharing.onLeave()
                withTimeout(5.seconds) { left.await() }
            }
            server.requests
                .last { it.method == HttpMethod.Delete }
                .url.encodedPath shouldBe "$PATH/people/user"
        }

        test("the owner shares a playlist, and sees what failed") {
            val server = FakeServer()
            val child = PlaylistPerson(UserId("child"), "Child")
            var people = listOf(child)
            val saved = CompletableDeferred<Unit>()
            server.bodies["$PATH/people"] = { json.encodeToString(PlaylistPeople(people, canInvite = true)) }
            server.bodies["$PATH/people/child"] = {
                people = listOf(child.copy(right = PlaylistRight.EDIT))
                saved.complete(Unit)
                ""
            }
            server.openPlaylist(Playlist(id, "List", 1)) { models ->
                models.awaitModel<PlaylistScreenModel.Loaded>().sharing.onShare()

                suspend fun awaitPeople(predicate: (PlaylistPeopleModel) -> Boolean) =
                    models
                        .awaitModel<PlaylistScreenModel.Loaded> { it.sharing.people?.let(predicate) == true }
                        .sharing.people
                        .shouldNotBeNull()
                awaitPeople { it.people == listOf(child) }.onSetRight(child.id, PlaylistRight.EDIT)
                val changed = awaitPeople { it.people?.single()?.right == PlaylistRight.EDIT }
                withTimeout(5.seconds) { saved.await() }
                server.bodies.remove("$PATH/people/child")
                changed.onSetRight(child.id, null)
                awaitPeople { it.message != null && it.people?.single()?.right == PlaylistRight.EDIT }
                    .message shouldBe "Couldn't change who can see this playlist."
                changed.onDismiss()
                models.awaitModel<PlaylistScreenModel.Loaded> { it.sharing.people == null }
            }
            val sent = server.requests.first { it.method == HttpMethod.Put }
            (sent.body as TextContent).text shouldBe """{"right":"EDIT"}"""
        }

        test("a right that couldn't be changed is shown as it was, also without the server") {
            val server = FakeServer()
            val child = PlaylistPerson(UserId("child"), "Child", PlaylistRight.EDIT)
            server.bodies["$PATH/people"] = { json.encodeToString(PlaylistPeople(listOf(child), canInvite = true)) }
            server.openPlaylist(Playlist(id, "List", 1)) { models ->
                models.awaitModel<PlaylistScreenModel.Loaded>().sharing.onShare()
                val loaded = models.awaitModel<PlaylistScreenModel.Loaded> {
                    it.sharing.people
                        ?.people
                        ?.singleOrNull() == child
                }
                server.bodies.remove("$PATH/people")
                loaded.sharing.people
                    .shouldNotBeNull()
                    .onSetRight(child.id, null)
                val failed = models.awaitModel<PlaylistScreenModel.Loaded> {
                    val people = it.sharing.people
                    people?.message != null && people.people?.singleOrNull() == child
                }
                failed.sharing.people?.message shouldBe "Couldn't change who can see this playlist."
            }
        }

        test("nobody is offered to add titles to a playlist that they only see") {
            val server = FakeServer()
            val lists = listOf(Playlist(id, "Mine", 1), Playlist(UserListId("other"), "Other", 1, ownerName = "Anna", canEdit = false))
            server.bodies["/api/playlists"] = { json.encodeToString(lists) }
            val client = server.client()
            present({
                producePlaylistPicker(client.playlists, MetadataId("a"), isOpen = true, onDismiss = {}, onFeedback = {}) as Any
            }) { models ->
                models.awaitModel<PlaylistPickerModel> { it.playlists != null }.playlists?.map { it.name } shouldBe listOf("Mine")
            }
        }
    })
