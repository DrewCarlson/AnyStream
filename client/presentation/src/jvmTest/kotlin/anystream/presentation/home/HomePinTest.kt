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
package anystream.presentation.home

import anystream.client.json
import anystream.models.UserListId
import anystream.models.api.HomeLayout
import anystream.models.api.HomeRow
import anystream.models.api.Playlist
import anystream.models.api.PlaylistResponse
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.changes
import anystream.presentation.playlist.PlaylistScreenModel
import anystream.presentation.playlist.PlaylistScreenPresenter
import anystream.presentation.playlist.PlaylistScreenProps
import anystream.presentation.present
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Duration.Companion.milliseconds

private val id = UserListId("list")
private const val ROW = "/api/home/rows/playlist:list"

private suspend fun FakeServer.openPlaylist(block: suspend (StateFlow<Any>) -> Unit) {
    bodies["/api/playlists/list"] = { json.encodeToString(PlaylistResponse(Playlist(id, "List", 0), emptyList())) }
    val client = client()
    val presenter = PlaylistScreenPresenter(client)
    val props = PlaylistScreenProps(id, changes(client))
    present({ presenter.model(props) }, block)
}

private fun FakeServer.rowsAre(vararg rows: HomeRow) {
    bodies["/api/home/layout"] = { json.encodeToString(HomeLayout(rows.toList())) }
}

class HomePinTest :
    FunSpec({
        test("a playlist is added to the home screen and removed at once") {
            val server = FakeServer()
            // It is offered again when the row is hidden.
            server.rowsAre(HomeRow("playlist:list", "List", isHidden = true), HomeRow("playlist:other", "Other"))
            server.bodies[ROW] = { "" }
            server.openPlaylist { models ->
                val pin = models.awaitModel<PlaylistScreenModel.Loaded> { it.homePin != null }.homePin.shouldNotBeNull()
                pin.label shouldBe "Show on home"
                pin.toggle()
                val pinned = models.awaitModel<PlaylistScreenModel.Loaded> { it.homePin?.isPinned == true }.homePin.shouldNotBeNull()
                pinned.label shouldBe "Remove from home"
                pinned.toggle()
                models.awaitModel<PlaylistScreenModel.Loaded> { it.homePin?.isPinned == false }.message.shouldBeNull()
                delay(100.milliseconds)
            }
            server.requests.filter { it.method != HttpMethod.Get }.map { "${it.method.value} ${it.url.encodedPath}" } shouldContainExactly
                listOf("PUT $ROW", "DELETE $ROW")
        }

        test("a row that the server refuses is taken back with the reason") {
            val server = FakeServer()
            server.rowsAre()
            server.bodies[ROW] = { "" }
            server.statuses[ROW] = HttpStatusCode.Conflict
            server.openPlaylist { models ->
                models.awaitModel<PlaylistScreenModel.Loaded> { it.homePin != null }.homePin?.toggle()
                val refused = models.awaitModel<PlaylistScreenModel.Loaded> { it.message != null }
                refused.message shouldBe "You can add up to 20 rows to your home screen. Remove another one first."
                refused.homePin?.isPinned shouldBe false
            }
        }

        test("two quick changes that both fail leave what the server has") {
            val server = FakeServer()
            server.rowsAre()
            val answer = CompletableDeferred<Unit>()
            server.bodies[ROW] = {
                answer.await()
                ""
            }
            server.statuses[ROW] = HttpStatusCode.InternalServerError
            server.openPlaylist { models ->
                models.awaitModel<PlaylistScreenModel.Loaded> { it.homePin != null }.homePin?.toggle()
                models.awaitModel<PlaylistScreenModel.Loaded> { it.homePin?.isPinned == true }.homePin?.toggle()
                models.awaitModel<PlaylistScreenModel.Loaded> { it.homePin?.isPinned == false }
                answer.complete(Unit)
                delay(100.milliseconds)
                models.awaitModel<PlaylistScreenModel.Loaded> { it.message != null }.homePin?.isPinned shouldBe false
            }
        }

        test("nothing is offered while the rows are unknown") {
            FakeServer().openPlaylist { models ->
                models.awaitModel<PlaylistScreenModel.Loaded>()
                delay(100.milliseconds)
                models.awaitModel<PlaylistScreenModel.Loaded>().homePin.shouldBeNull()
            }
        }
    })
