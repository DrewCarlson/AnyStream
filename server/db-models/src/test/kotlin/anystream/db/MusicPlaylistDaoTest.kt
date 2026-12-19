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

import anystream.models.ContentAccess
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.UserListId
import anystream.models.api.MusicTrack
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe

class MusicPlaylistDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val music by bindForTest({ MusicDao(db, MetadataDao(db), TagsDao(db), MediaLinkDao(db)) })
        val playlists by bindForTest({ MusicPlaylistDao(db, music) })
        val user = UserId("user")

        suspend fun tracks(
            playlist: UserListId,
            access: ContentAccess = ContentAccess.All,
        ): List<MusicTrack> = playlists.findWithTracks(user, playlist, access).shouldNotBeNull().tracks

        suspend fun ids(
            playlist: UserListId,
            access: ContentAccess = ContentAccess.All,
        ) = tracks(playlist, access).map { it.id.value }

        suspend fun add(
            playlist: UserListId,
            title: String,
            access: ContentAccess = ContentAccess.All,
        ) = playlists.add(user, playlist, MetadataId(title), access)

        suspend fun createPlaylist(): UserListId {
            library.addUser(user.value)
            return playlists.create(user, "Playlist").id
        }

        test("albums and artists stand for their tracks in the order they are played in") {
            val id = createPlaylist()
            library.addAlbum("old", artist = "artist", tracks = 3, year = 1990)
            library.addAlbum("new", artist = "artist", tracks = 1, year = 2000)
            db.execute("UPDATE metadata SET parent_index = 2 WHERE id = 'old-1'")
            db.execute("UPDATE metadata SET parent_index = 1 WHERE id IN ('old-2', 'old-3')")

            add(id, "old-3") shouldBe 1
            add(id, "old") shouldBe 2
            ids(id) shouldBe listOf("old-3", "old-2", "old-1")
            add(id, "old") shouldBe 0
            add(id, "artist") shouldBe 1
            ids(id) shouldBe listOf("old-3", "old-2", "old-1", "new-1")
            playlists.find(user, id, ContentAccess.All)?.size shouldBe 4

            val other = playlists.create(user, "Other").id
            add(other, "artist") shouldBe 4
            ids(other) shouldBe listOf("new-1", "old-2", "old-3", "old-1")
        }

        test("tracks are moved and removed") {
            val id = createPlaylist()
            library.addAlbum("a", tracks = 3)
            add(id, "a")
            playlists.move(user, id, MetadataId("a-3"), before = MetadataId("a-1")) shouldBe true
            playlists.move(user, id, MetadataId("a-1"), before = null) shouldBe true
            ids(id) shouldBe listOf("a-3", "a-2", "a-1")
            playlists.remove(user, id, MetadataId("a-2")) shouldBe true
            playlists.remove(user, id, MetadataId("a-2")) shouldBe false
            ids(id) shouldBe listOf("a-3", "a-1")
        }

        test("tracks are only shown while the user can play them") {
            val id = createPlaylist()
            library.addAlbum("shown", minAge = 6)
            library.addAlbum("adult", minAge = 18)
            library.addAlbum("other", minAge = 6, directory = library.addDirectory(MediaKind.MUSIC))
            listOf("other", "adult", "shown").forEach { add(id, it) shouldBe 1 }

            val access = ContentAccess(setOf(library.libraryId(MediaKind.MUSIC)), maxAge = 12)
            ids(id, access) shouldBe listOf("shown-1")
            playlists.findAll(user, access).map { it.size } shouldBe listOf(1)
            listOf("adult", "adult-1", "other", "other-artist", "unknown").forEach { add(id, it, access).shouldBeNull() }

            db.execute("UPDATE media_link SET missing_since = 1 WHERE metadata_id = 'adult-1'")
            ids(id) shouldBe listOf("other-1", "shown-1")
            playlists.find(user, id, ContentAccess.All)?.size shouldBe 2
            db.execute("UPDATE media_link SET missing_since = NULL")
            ids(id) shouldBe listOf("other-1", "adult-1", "shown-1")
        }

        test("nobody else can read or change a playlist") {
            val id = createPlaylist()
            library.addAlbum("a")
            add(id, "a") shouldBe 1
            val other = library.addUser("other")
            playlists.findAll(other, ContentAccess.All).shouldBeEmpty()
            playlists.findWithTracks(other, id, ContentAccess.All).shouldBeNull()
            playlists.add(other, id, MetadataId("a"), ContentAccess.All).shouldBeNull()
            playlists.move(other, id, MetadataId("a-1"), before = null) shouldBe false
            playlists.remove(other, id, MetadataId("a-1")) shouldBe false
            playlists.rename(other, id, "Mine") shouldBe false
            playlists.delete(other, id) shouldBe false
            ids(id) shouldBe listOf("a-1")
        }

        test("playlists of videos and of music don't know each other") {
            val id = createPlaylist()
            val videos = PlaylistDao(db)
            val videoId = videos.create(user, "Videos").id
            library.addAlbum("a")
            library.addMovie("movie")
            add(id, "a") shouldBe 1
            videos.add(user, videoId, MetadataId("movie"), ContentAccess.All) shouldBe 1

            playlists.findAll(user, ContentAccess.All).map { it.id } shouldBe listOf(id)
            videos.findAll(user, ContentAccess.All).map { it.id } shouldBe listOf(videoId)
            add(id, "movie").shouldBeNull()
            videos.add(user, videoId, MetadataId("a-1"), ContentAccess.All).shouldBeNull()

            videos.find(user, id, ContentAccess.All).shouldBeNull()
            videos.add(user, id, MetadataId("movie"), ContentAccess.All).shouldBeNull()
            videos.remove(user, id, MetadataId("a-1")) shouldBe false
            videos.rename(user, id, "Other") shouldBe false
            videos.delete(user, id) shouldBe false
            playlists.findWithTracks(user, videoId, ContentAccess.All).shouldBeNull()
            playlists.delete(user, videoId) shouldBe false
            WatchlistDao(db).add(user, MetadataId("movie"), ContentAccess.All)
            playlists.findAll(user, ContentAccess.All).map { it.id } shouldBe listOf(id)
        }

        test("the tracks that a user sees are replaced, hidden ones stay") {
            val id = createPlaylist()
            library.addAlbum("a", tracks = 3, minAge = 6)
            library.addAlbum("adult", minAge = 18)
            val child = ContentAccess(maxAge = 12)

            fun titles(vararg ids: String) = ids.map(::MetadataId)
            playlists.addTracks(user, id, titles("a-1", "adult-1", "a-2", "a-1"), ContentAccess.All) shouldBe true
            ids(id) shouldBe listOf("a-1", "adult-1", "a-2")
            playlists.replaceTracks(user, id, titles("a-3", "a-1", "adult-1"), child) shouldBe true
            ids(id) shouldBe listOf("adult-1", "a-3", "a-1")

            val other = library.addUser("other")
            playlists.addTracks(other, id, titles("a-2"), ContentAccess.All) shouldBe false
            playlists.replaceTracks(other, id, titles("a-2"), ContentAccess.All) shouldBe false
            playlists.findCreationTimes(user).keys shouldBe setOf(id)
            playlists.findCreationTimes(other).size shouldBe 0
        }
    })
