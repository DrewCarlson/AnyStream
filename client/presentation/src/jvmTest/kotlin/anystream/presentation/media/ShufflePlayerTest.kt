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
package anystream.presentation.media

import anystream.client.api.ShuffledShow
import anystream.client.json
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserListId
import anystream.models.api.PlaylistItem
import anystream.presentation.FakeServer
import anystream.presentation.player.findAdjacentTitles
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

private const val PATH = "/api/media/show/shuffle"

private val showId = MetadataId("show")

private fun item(
    name: String,
    file: String? = "file-$name",
) = PlaylistItem(MetadataId(name), name, mediaLinkId = file?.let(::MediaLinkId))

class ShufflePlayerTest :
    FunSpec({
        val played = mutableListOf<Pair<MediaLinkId, UserListId?>>()
        val messages = mutableListOf<String>()
        val work = SupervisorJob()

        beforeTest {
            played.clear()
            messages.clear()
        }

        fun FakeServer.player() =
            ShufflePlayer(
                playlists = client().playlists,
                scope = CoroutineScope(work + Dispatchers.Unconfined),
                onPlay = { file, list -> played += file to list },
                onMessage = { messages += it },
            )

        test("one episode is played alone, all of them like a playlist") {
            val server = FakeServer()
            server.bodies[PATH] = { json.encodeToString(listOf(item("missing", file = null), item("b"), item("a"))) }
            val player = server.player()
            player.playOne(showId)
            work.children.forEach { it.join() }
            player.playAll(showId)
            work.children.forEach { it.join() }
            played.map { it.first } shouldContainExactly listOf(MediaLinkId("file-b"), MediaLinkId("file-b"))
            played[0].second.shouldBeNull()
            val list = played[1].second.shouldNotBeNull()
            ShuffledShow.parse(list)?.showId shouldBe showId

            val around = server.client().playlists.findAdjacentTitles(list, MediaLinkId("file-b"), null)
            around.previous.shouldBeNull()
            around.next?.mediaLinkId shouldBe MediaLinkId("file-a")
            // The order has to be the same.
            server.requests
                .mapNotNull { it.url.parameters["seed"] }
                .takeLast(2)
                .distinct()
                .size shouldBe 1
        }

        test("a message tells why nothing is played") {
            val server = FakeServer()
            val player = server.player()
            player.playAll(showId)
            work.children.forEach { it.join() }
            server.bodies[PATH] = { "[]" }
            player.playAll(showId)
            work.children.forEach { it.join() }
            played.shouldBeEmpty()
            messages shouldContainExactly
                listOf("Couldn't pick an episode. Check your connection and try again", "There are no episodes to play")
        }
    })
