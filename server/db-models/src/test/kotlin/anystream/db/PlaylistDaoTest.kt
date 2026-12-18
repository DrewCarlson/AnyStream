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
package anystream.db

import anystream.db.tables.references.USER
import anystream.db.tables.references.USER_LIST
import anystream.db.tables.references.USER_LIST_ITEM
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.UserListId
import anystream.models.api.Playlist
import anystream.models.api.PlaylistEpisode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.reactive.awaitFirstOrNull

class PlaylistDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val playlists by bindForTest({ PlaylistDao(db) })
        val user = UserId("user")

        suspend fun ids(
            playlist: UserListId,
            access: ContentAccess = ContentAccess.All,
        ) = playlists.findItems(playlist, access).map { it.metadataId.value }

        /** A playlist with a movie for each of the [names]. */
        suspend fun playlistOf(vararg names: String): UserListId {
            library.addUser(user.value)
            val id = playlists.create(user, "Playlist").id
            names.forEach { playlists.add(user, id, library.addMovie(it), ContentAccess.All) shouldBe 1 }
            return id
        }

        test("titles are moved in front of another one or to the end") {
            val id = playlistOf("a", "b", "c", "d")

            suspend fun move(
                title: String,
                before: String?,
            ) = playlists.move(user, id, MetadataId(title), before?.let(::MetadataId))

            move("d", before = "b") shouldBe true
            ids(id) shouldBe listOf("a", "d", "b", "c")
            move("a", before = null) shouldBe true
            ids(id) shouldBe listOf("d", "b", "c", "a")
            move("d", before = "c") shouldBe true
            ids(id) shouldBe listOf("b", "d", "c", "a")
            move("c", before = "c") shouldBe true
            move("a", before = null) shouldBe true
            // One of them was removed on another device.
            move("a", before = "gone") shouldBe false
            move("gone", before = null) shouldBe false
            ids(id) shouldBe listOf("b", "d", "c", "a")

            playlists.remove(user, id, MetadataId("d")) shouldBe true
            playlists.remove(user, id, MetadataId("d")) shouldBe false
            playlists.add(user, id, MetadataId("d"), ContentAccess.All) shouldBe 1
            ids(id) shouldBe listOf("b", "c", "a", "d")
        }

        test("a title is in a playlist only once") {
            val id = playlistOf("a", "b")
            playlists.add(user, id, MetadataId("a"), ContentAccess.All) shouldBe 0
            ids(id) shouldBe listOf("a", "b")

            val show = library.addShow("show", mapOf(1 to 3))
            playlists.add(user, id, MetadataId("show-s1e2"), ContentAccess.All) shouldBe 1
            playlists.add(user, id, show, ContentAccess.All) shouldBe 2
            ids(id) shouldBe listOf("a", "b", "show-s1e2", "show-s1e1", "show-s1e3")
            playlists.find(user, id, ContentAccess.All)?.size shouldBe 5
        }

        test("seasons and shows stand for their episodes with a file") {
            val id = playlistOf()
            val show = library.addShow("show", mapOf(0 to 1, 1 to 2, 2 to 2, 10 to 1), hasFile = { season, episode ->
                season != 1 ||
                    episode != 2
            })
            library.addFile(listOf(MetadataId("show-s2e2"), MetadataId("show-s1e2")), show)
            playlists.add(user, id, show, ContentAccess.All) shouldBe 5
            ids(id) shouldBe listOf("show-s1e1", "show-s1e2", "show-s2e1", "show-s2e2", "show-s10e1")
            playlists.findItems(id, ContentAccess.All).first().run {
                title shouldBe "show-s1e1"
                episode shouldBe PlaylistEpisode(show, "show", seasonNumber = 1, number = 1)
            }

            playlists.add(user, id, MetadataId("show-s0"), ContentAccess.All) shouldBe 1
            ids(id).last() shouldBe "show-s0e1"
            val empty = library.addShow("empty", mapOf(1 to 2), hasFile = { _, _ -> false })
            playlists.add(user, id, empty, ContentAccess.All) shouldBe 0
            playlists.add(user, id, MetadataId("unknown"), ContentAccess.All).shouldBeNull()
        }

        test("nobody else can read or change a playlist") {
            val id = playlistOf("a", "b")
            val other = library.addUser("other")
            playlists.find(other, id, ContentAccess.All).shouldBeNull()
            playlists.findAll(other, ContentAccess.All).shouldBeEmpty()
            playlists.add(other, id, MetadataId("a"), ContentAccess.All).shouldBeNull()
            playlists.remove(other, id, MetadataId("a")) shouldBe false
            playlists.move(other, id, MetadataId("a"), before = null) shouldBe false
            playlists.rename(other, id, "Mine") shouldBe false
            playlists.delete(other, id) shouldBe false
            playlists.findAll(user, ContentAccess.All) shouldBe listOf(
                Playlist(id, "Playlist", size = 2, posterIds = listOf(MetadataId("a"), MetadataId("b"))),
            )
            ids(id) shouldBe listOf("a", "b")
        }

        test("the watchlist is no playlist") {
            val id = playlistOf("a")
            WatchlistDao(db).add(user, MetadataId("a"), ContentAccess.All)
            playlists.findAll(user, ContentAccess.All).map { it.id } shouldBe listOf(id)
            val watchlist = db.fetch(USER_LIST).mapNotNull { it.id }.single { it != id }
            playlists.find(user, watchlist, ContentAccess.All).shouldBeNull()
            playlists.delete(user, watchlist) shouldBe false
            playlists.rename(user, watchlist, "Playlist") shouldBe false
        }

        test("playlists are listed by name with what the user can see") {
            val id = playlistOf("a")
            playlists.add(user, id, library.addMovie("adults", minAge = 18), ContentAccess.All)
            playlists.add(user, id, library.addMovie("children", minAge = 6), ContentAccess.All)
            playlists.create(user, "another")
            playlists.create(user, "Zoo")
            playlists.rename(user, id, "Movies") shouldBe true
            playlists.findAll(user, ContentAccess.All).map { it.name to it.size } shouldBe
                listOf("another" to 0, "Movies" to 3, "Zoo" to 0)

            val access = ContentAccess(maxAge = 12)
            playlists.find(user, id, access)?.size shouldBe 1
            ids(id, access) shouldBe listOf("children")
            playlists.add(user, id, MetadataId("adults"), access).shouldBeNull()
        }

        test("the cover shows the first titles, and episodes as their show") {
            val id = playlistOf("a", "b")
            playlists.add(user, id, library.addShow("show", mapOf(1 to 2)), ContentAccess.All) shouldBe 2
            listOf("c", "d").forEach { playlists.add(user, id, library.addMovie(it), ContentAccess.All) }
            playlists.move(user, id, MetadataId("b"), before = MetadataId("a")) shouldBe true
            playlists
                .findAll(user, ContentAccess.All)
                .single()
                .posterIds
                .map { it.value } shouldBe listOf("b", "a", "show", "c")
        }

        test("titles stay without files, and nothing is left of a deleted playlist or user") {
            val id = playlistOf("a", "b")
            db.execute("UPDATE media_link SET missing_since = 1")
            ids(id) shouldBe listOf("a", "b")
            playlists.delete(user, id) shouldBe true
            db.fetchCount(USER_LIST_ITEM) shouldBe 0

            val second = playlists.create(user, "Second").id
            playlists.add(user, second, MetadataId("a"), ContentAccess.All).shouldNotBeNull()
            db.deleteFrom(USER).awaitFirstOrNull()
            db.fetchCount(USER_LIST) + db.fetchCount(USER_LIST_ITEM) shouldBe 0
        }
    })
