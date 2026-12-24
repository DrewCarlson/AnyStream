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
import anystream.db.tables.references.USER_LIST_SHARE
import anystream.models.AuthSource
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.UserListId
import anystream.models.api.PlaylistPerson
import anystream.models.api.PlaylistRight
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.reactive.awaitFirstOrNull

class PlaylistShareDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val playlists by bindForTest({ PlaylistDao(db) })
        val shares by bindForTest({ PlaylistShareDao(db) })
        val owner = UserId("owner")
        val friend = UserId("friend")
        val child = UserId("child")

        /** With a movie for everybody and one for adults. */
        suspend fun sharedPlaylist(): UserListId {
            listOf(owner, friend).forEach { library.addUser(it.value) }
            val profile = createUserObject(1).copy(
                id = child,
                displayName = "Child",
                passwordHash = null,
                authSource = AuthSource.MANAGED,
                householdId = owner,
            )
            HouseholdDao(db).insertProfile(profile, ContentAccess.All).shouldNotBeNull()
            val id = playlists.create(owner, "Weekend").id
            listOf(library.addMovie("family", minAge = 6), library.addMovie("adults", minAge = 18)).forEach {
                playlists.add(owner, id, it, ContentAccess.All)
            }
            return id
        }

        test("a shared playlist is listed with its owner and only has what the user can see") {
            val id = sharedPlaylist()
            val access = ContentAccess(maxAge = 12)
            playlists.findAll(owner, ContentAccess.All).single().isShared shouldBe false
            shares.share(owner, id, child, PlaylistRight.VIEW) shouldBe true

            playlists.findAll(child, access).single().run {
                name shouldBe "Weekend"
                ownerName shouldBe "Test0"
                canEdit shouldBe false
                isShared shouldBe false
                size shouldBe 1
                posterIds shouldBe listOf(MetadataId("family"))
            }
            playlists.find(owner, id, ContentAccess.All).shouldNotBeNull().run {
                listOf(ownerName, canEdit, isShared, size) shouldBe listOf(null, true, true, 2)
            }
            playlists.findAll(friend, ContentAccess.All).shouldBeEmpty()
        }

        test("only the right to edit allows changing the titles, everything else is up to the owner") {
            val id = sharedPlaylist()
            val movie = library.addMovie("movie")
            shares.share(owner, id, child, PlaylistRight.VIEW)

            suspend fun changes() =
                listOf(
                    playlists.add(child, id, movie, ContentAccess.All) == 1,
                    playlists.move(child, id, MetadataId("adults"), before = MetadataId("family")),
                    playlists.remove(child, id, MetadataId("adults")),
                )
            changes() shouldBe listOf(false, false, false)
            shares.share(owner, id, child, PlaylistRight.EDIT) shouldBe true
            changes() shouldBe listOf(true, true, true)
            playlists.findItems(id, ContentAccess.All).map { it.metadataId.value } shouldBe listOf("family", "movie")

            playlists.rename(child, id, "Mine") shouldBe false
            playlists.delete(child, id) shouldBe false
            shares.findPeople(child, id).shouldBeNull()
            shares.share(child, id, child, PlaylistRight.EDIT) shouldBe false
            shares.invite(child, id, "friend", PlaylistRight.VIEW) shouldBe false
        }

        test("others than the household are only found by their username") {
            val id = sharedPlaylist()
            shares.findPeople(owner, id).shouldNotBeNull().run {
                people shouldBe listOf(PlaylistPerson(child, "Child"))
                canInvite shouldBe true
            }
            shares.share(owner, id, friend, PlaylistRight.VIEW) shouldBe false
            // The username of a profile is its id for others, and nobody shares with themselves.
            listOf("unknown", "test1", "owner").forEach { shares.invite(owner, id, it, PlaylistRight.VIEW) shouldBe false }
            shares.invite(owner, id, "Friend", PlaylistRight.VIEW) shouldBe true
            shares.share(owner, id, friend, PlaylistRight.EDIT) shouldBe true
            shares.findPeople(owner, id)?.people shouldBe
                listOf(PlaylistPerson(child, "Child"), PlaylistPerson(friend, "Test0", PlaylistRight.EDIT))
            shares.findViewers(id) shouldContainExactlyInAnyOrder listOf(owner, friend)

            val ofChild = playlists.create(child, "Cartoons").id
            shares.findPeople(child, ofChild).shouldNotBeNull().run {
                people shouldBe listOf(PlaylistPerson(owner, "Test0"))
                canInvite shouldBe false
            }
            shares.invite(child, ofChild, "friend", PlaylistRight.VIEW) shouldBe false
            shares.share(child, ofChild, owner, PlaylistRight.VIEW) shouldBe true
        }

        test("the owner takes a playlist back, and others leave it") {
            val id = sharedPlaylist()
            shares.share(owner, id, child, PlaylistRight.VIEW)
            shares.invite(owner, id, "friend", PlaylistRight.EDIT)
            shares.remove(friend, id, child) shouldBe false
            shares.remove(friend, id, friend) shouldBe true
            shares.remove(owner, id, child) shouldBe true
            shares.remove(owner, id, child) shouldBe false
            listOf(friend, child).forEach { playlists.find(it, id, ContentAccess.All).shouldBeNull() }
            shares.findViewers(id) shouldBe listOf(owner)
        }

        test("nothing is left of a deleted playlist or user, and a watchlist can't be shared") {
            val id = sharedPlaylist()
            shares.share(owner, id, child, PlaylistRight.VIEW)
            playlists.delete(owner, id) shouldBe true
            db.fetchCount(USER_LIST_SHARE) shouldBe 0

            WatchlistDao(db).add(owner, MetadataId("family"), ContentAccess.All)
            val watchlist = db.fetchValues("SELECT id FROM user_list").single().toString()
            shares.share(owner, UserListId(watchlist), child, PlaylistRight.VIEW) shouldBe false

            val second = playlists.create(owner, "Second").id
            shares.invite(owner, second, "friend", PlaylistRight.VIEW) shouldBe true
            db.deleteFrom(USER).where(USER.ID.eq(friend)).awaitFirstOrNull()
            db.fetchCount(USER_LIST_SHARE) shouldBe 0
        }
    })
