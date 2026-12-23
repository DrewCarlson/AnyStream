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
import anystream.models.Descriptor
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

class StorageDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val dao by bindForTest({ StorageDao(db) })
        val now = Clock.System.now()

        suspend fun filesOf(title: String) = MediaLinkDao(db).findByMetadataId(MetadataId(title), ContentAccess.All).map { it.id }

        fun set(
            file: MediaLinkId,
            column: String,
            value: Any,
        ) = db.execute("UPDATE media_link SET $column = ? WHERE id = ?", value, file.value)

        test("folders have the size of all their files that aren't missing") {
            val movie = library.addMovie("movie")
            set(filesOf("movie").single(), "size_bytes", 100)
            set(library.addFile(movie, descriptor = Descriptor.SUBTITLE), "size_bytes", 5)
            val missing = library.addFile(movie)
            set(missing, "size_bytes", 1_000)
            set(missing, "missing_since", now.toString())
            library.addAlbum("album")

            val movies = library.libraryId(MediaKind.MOVIE)
            dao.findFolderSizes(ContentAccess.All).shouldContainExactlyInAnyOrder(
                FolderSize(movies, "/movie", 105, 2),
                // Not scanned since sizes are stored.
                FolderSize(library.libraryId(MediaKind.MUSIC), "/music", 0, 1),
            )
            dao.findFolderSizes(ContentAccess(setOf(movies))).map { it.libraryId } shouldBe listOf(movies)
        }

        test("movies and shows are sorted by the size of their videos") {
            library.addMovie("movie")
            val show = library.addShow("show", mapOf(1 to 2))
            library.addMovie("adult", minAge = 18)
            library.addAlbum("album")
            set(library.addFile(show, descriptor = Descriptor.IMAGE), "size_bytes", 9_000)
            set(filesOf("movie").single(), "size_bytes", 150)
            listOf("show-s1e1", "show-s1e2").forEach { set(filesOf(it).single(), "size_bytes", 100) }

            val all = dao.findTitles(null, ContentAccess.All)
            all.map { Triple(it.id.value, it.sizeBytes, it.files) } shouldBe
                listOf(Triple("show", 200L, 2), Triple("movie", 150L, 1), Triple("adult", 0L, 1))
            dao.findTitles(null, ContentAccess(maxAge = 12, allowsUnrated = true)).map { it.id.value } shouldBe listOf("show", "movie")
            dao.findTitles(library.libraryId(MediaKind.TV), ContentAccess.All).map { it.id.value } shouldBe listOf("show")
        }

        test("what anybody watched or what is new isn't unused") {
            val (user, other) = listOf("user", "other").map { library.addUser(it) }
            val movies = listOf("never", "new", "position", "marked", "history", "long-ago").map { library.addMovie(it) }
            val show = library.addShow("show", mapOf(1 to 2))
            db.execute("UPDATE media_link SET created_at = ? WHERE metadata_id <> 'new'", (now - 500.days).toString())
            library.addPosition(user, MetadataId("position"), updatedAt = now - 10.days)
            WatchedMediaDao(db).markWatched(other, MetadataId("marked"), now - 20.days)
            WatchedMediaDao(db).markWatched(other, MetadataId("show-s1e2"), now - 20.days)
            WatchedMediaDao(db).markWatched(user, MetadataId("long-ago"), now - 400.days)
            val file = filesOf("history").single()
            val state = PlaybackState(
                PlaybackStateId("state"),
                file,
                MetadataId("history"),
                user,
                1.minutes,
                100.minutes,
                now - 30.days,
                now - 30.days,
            )
            PlaybackHistoryDao(db).insert(state, now - 30.days, 1.minutes, isComplete = false)

            val unused = dao.findTitles(null, ContentAccess.All, unusedSince = now - 365.days)
            unused.map { it.id.value } shouldBe listOf("long-ago", "never")
            unused.map { it.lastWatchedAt == null } shouldBe listOf(false, true)
            dao.findTitles(null, ContentAccess.All).size shouldBe movies.size + 1
            (dao.findTitles(null, ContentAccess.All).single { it.id == show }.lastWatchedAt == null) shouldBe false
        }

        test("only titles with several videos have versions") {
            val movie = library.addMovie("movie")
            library.addMovie("single")
            library.addExtra(MetadataId("single"))
            library.addFile(MetadataId("single"), descriptor = Descriptor.SUBTITLE)
            val show = library.addShow("show", mapOf(1 to 2))
            val episode = MetadataId("show-s1e1")
            set(library.addFile(episode, show), "size_bytes", 500)
            val large = library.addFile(movie)
            set(large, "size_bytes", 50)

            dao.findTitlesWithVersions(null, ContentAccess.All) shouldBe listOf(episode, movie)
            dao.findTitlesWithVersions(library.libraryId(MediaKind.MOVIE), ContentAccess.All) shouldBe listOf(movie)
            dao.findVersions(listOf(movie), null, ContentAccess.All).map { it.id } shouldBe
                listOf(large) + (filesOf("movie") - large)
        }

        test("the videos of titles and single ones are found, but none that the user can't see") {
            val show = library.addShow("show", mapOf(1 to 2))
            library.addMovie("adult", minAge = 18)
            val movie = library.addMovie("movie")
            val copy = library.addFile(movie)
            val hidden = filesOf("adult").single()
            val episodes = filesOf("show-s1e1") + filesOf("show-s1e2")

            val limited = ContentAccess(maxAge = 12, allowsUnrated = true)

            dao.findVideosOfTitles(listOf(show), null, ContentAccess.All).map { it.id } shouldContainExactlyInAnyOrder episodes
            dao.findVideosOfTitles(listOf(show), library.libraryId(MediaKind.MOVIE), ContentAccess.All).shouldBeEmpty()
            dao.findVideosOfTitles(listOf(MetadataId("adult")), null, limited).shouldBeEmpty()
            dao.findVideos(listOf(copy, hidden), ContentAccess.All).map { it.id } shouldContainExactlyInAnyOrder listOf(copy, hidden)
            dao.findVideos(listOf(copy, hidden), limited).map { it.id } shouldBe listOf(copy)
            dao.findVideos(emptyList(), ContentAccess.All).shouldBeEmpty()
        }
    })
