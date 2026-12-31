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

import anystream.db.tables.references.MUSIC_LISTEN
import anystream.models.ContentAccess
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.TagType
import anystream.models.UserId
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicListensResponse
import anystream.models.api.MusicTrack
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class MusicListenDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val dao by bindForTest({ MusicListenDao(db, MusicDao(db, MetadataDao(db), TagsDao(db), MediaLinkDao(db))) })
        val now = Instant.parse("2026-06-01T20:00:00Z")

        suspend fun fileOf(id: String) = MediaLinkDao(db).findByMetadataId(MetadataId(id), ContentAccess.All).single().id

        suspend fun listen(
            user: UserId,
            track: String,
            ago: Duration,
        ): Int? = dao.insert(user, fileOf(track), now - ago, 2.minutes)

        suspend fun find(
            user: UserId,
            access: ContentAccess = ContentAccess.All,
        ): MusicListensResponse = dao.find(user, library.libraryId(MediaKind.MUSIC), access, now)

        fun List<MusicAlbum>.ids() = map { it.id.value }

        fun List<MusicTrack>.trackIds() = map { it.id.value }

        test("albums and tracks are sorted by when and how often they were heard") {
            val user = library.addUser("user")
            library.addAlbum("often", tracks = 2)
            library.addAlbum("late")
            library.addAlbum("old")
            library.addAlbum("never")
            repeat(3) { listen(user, "often-1", 3.days + it.hours) }
            listen(user, "often-2", 4.days)
            listen(user, "late-1", 1.hours)
            repeat(9) { listen(user, "old-1", 100.days + it.hours) }

            find(user).run {
                recentAlbums.ids() shouldBe listOf("late", "often", "old")
                topAlbums.ids() shouldBe listOf("often", "late")
                topTracks.trackIds() shouldBe listOf("often-1", "late-1", "often-2")
            }
            dao.findRecentAlbums(user, ContentAccess.All, limit = 2).ids() shouldBe listOf("late", "often")
        }

        test("users only find their own listens, in the libraries that they can see") {
            val user = library.addUser("user")
            val other = library.addUser("other")
            library.addAlbum("shown", minAge = 6)
            library.addAlbum("adult", minAge = 18)
            library.addAlbum("elsewhere", minAge = 6, directory = library.addDirectory(MediaKind.MUSIC))
            listOf("shown-1", "adult-1", "elsewhere-1").forEach { listen(user, it, 1.hours) }
            find(other).isEmpty() shouldBe true
            find(user).recentAlbums.ids() shouldContainExactlyInAnyOrder listOf("shown", "adult")
            dao.findRecentAlbums(user, ContentAccess.All, limit = 9).ids() shouldContainExactlyInAnyOrder
                listOf("shown", "adult", "elsewhere")
            dao.findRecentAlbums(user, ContentAccess(maxAge = 12), limit = 9).ids() shouldContainExactlyInAnyOrder
                listOf("shown", "elsewhere")
            dao.findRecentAlbums(other, ContentAccess.All, limit = 9).ids() shouldBe emptyList()

            val limited = find(user, ContentAccess(setOf(library.libraryId(MediaKind.MUSIC)), maxAge = 12))
            limited.recentAlbums.ids() shouldBe listOf("shown")
            limited.topAlbums.ids() shouldBe listOf("shown")
            limited.topTracks.trackIds() shouldBe listOf("shown-1")

            listen(other, "shown-1", 1.hours)
            dao.deleteAll(user)
            find(user).isEmpty() shouldBe true
            find(other).recentAlbums.ids() shouldBe listOf("shown")
        }

        test("a listen grows until it is deleted, and only tracks have any") {
            val user = library.addUser("user")
            library.addAlbum("album")
            library.addMovie("movie")
            listen(user, "movie", 1.hours).shouldBeNull()
            val id = listen(user, "album-1", 1.hours).shouldNotBeNull()
            dao.update(id, 3.minutes)
            db
                .selectFrom(MUSIC_LISTEN)
                .fetch()
                .single()
                .listenedMs shouldBe 180_000L
            dao.deleteAll(user)
            dao.update(id, 4.minutes)
            db.fetchCount(MUSIC_LISTEN) shouldBe 0
        }

        test("listens disappear with their track and their user") {
            val user = library.addUser("user")
            library.addAlbum("album", tracks = 2)
            listen(user, "album-1", 1.hours)
            listen(user, "album-2", 1.hours)
            db.execute("DELETE FROM metadata WHERE id = 'album-1'")
            db.fetchCount(MUSIC_LISTEN) shouldBe 1
            UserDao(db).deleteUser(user)
            db.fetchCount(MUSIC_LISTEN) shouldBe 0
        }

        test("a mix starts with what was chosen and prefers its genres") {
            val user = library.addUser("user")
            val tags = TagsDao(db)
            val jazz = tags.insertTag("Jazz", TagType.GENRE, null)
            library.addAlbum("start", tracks = 2)
            tags.insertMetadataGenreLink(MetadataId("start"), jazz)
            repeat(20) {
                tags.insertMetadataGenreLink(library.addAlbum("jazz-$it", tracks = 3), jazz)
                library.addAlbum("rock-$it", tracks = 3)
            }

            suspend fun mix(
                from: String,
                access: ContentAccess = ContentAccess.All,
            ) = dao.findMix(MetadataId(from), user, access, now, Random(1)).trackIds()

            mix("start-2").run {
                shouldHaveSize(50)
                first() shouldBe "start-2"
                none { it.startsWith("rock") } shouldBe true
            }
            mix("start").first().substringBeforeLast('-') shouldBe "start"
            mix("start-artist").first().substringBeforeLast('-') shouldBe "start"
            mix("start") shouldBe mix("start")
            mix("unknown").shouldBeEmpty()
        }

        test("a mix only has tracks that the user can see") {
            val user = library.addUser("user")
            library.addAlbum("one", minAge = 6)
            library.addAlbum("two", minAge = 6)
            library.addAlbum("adult", minAge = 18)
            library.addAlbum("elsewhere", minAge = 6, directory = library.addDirectory(MediaKind.MUSIC))
            val access = ContentAccess(setOf(library.libraryId(MediaKind.MUSIC)), maxAge = 12)
            dao.findMix(MetadataId("one"), user, access).trackIds() shouldBe listOf("one-1", "two-1")
            dao.findMix(MetadataId("adult"), user, access).shouldBeEmpty()
        }
    })
