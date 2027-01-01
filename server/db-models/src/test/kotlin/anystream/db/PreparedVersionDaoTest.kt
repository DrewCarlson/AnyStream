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

import anystream.data.PreparedFileQueries
import anystream.data.UserMediaStateQueries
import anystream.models.ContentAccess
import anystream.models.Descriptor
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PreparedVersionState.FAILED
import anystream.models.PreparedVersionState.QUEUED
import anystream.models.PreparedVersionState.READY
import anystream.models.PreparedVersionState.UNNEEDED
import anystream.models.VideoQuality
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe

class PreparedVersionDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val dao by bindForTest({ PreparedVersionDao(db) })
        val watchedMediaDao by bindForTest({ WatchedMediaDao(db) })
        val files by bindForTest({
            val mediaLinkDao = MediaLinkDao(db)
            val states = UserMediaStateQueries(db, MetadataDao(db), PlaybackStatesDao(db), watchedMediaDao)
            PreparedFileQueries(db, mediaLinkDao, states)
        })
        val hd = VideoQuality(1080, 8_000_000)
        val sd = VideoQuality(480, 1_500_000)

        suspend fun fileOf(id: MetadataId) = MediaLinkDao(db).findByMetadataId(id, ContentAccess.All).first().id

        suspend fun addFiles(vararg names: String): List<MediaLinkId> = names.map { fileOf(library.addMovie(it)) }

        suspend fun setScanned(
            id: MediaLinkId,
            size: Int,
            modifiedAt: Int,
        ) = db.execute("UPDATE media_link SET size_bytes = ?, modified_at = ? WHERE id = ?", size, modifiedAt, id.value)

        test("versions are converted in the order they were ordered, once for each quality") {
            val (first, second) = addFiles("first", "second")
            dao.findNext(0) shouldBe null
            dao.order(listOf(second, first, second), hd) shouldBe 2
            dao.order(listOf(first), hd) shouldBe 0
            dao.order(listOf(first), sd) shouldBe 1

            val queue = mutableListOf<Int>()
            var last = dao.findNext(0)
            val order = mutableListOf<Pair<MediaLinkId, VideoQuality>>()
            while (last != null) {
                queue += last.id
                order += last.mediaLinkId to last.quality
                last = dao.findNext(last.id)
            }
            order shouldBe listOf(second to hd, first to hd, first to sd)
            dao.countByState() shouldBe mapOf(QUEUED to 3)
            dao.find(null, QUEUED, offset = 1, limit = 1).map { it.id } shouldBe listOf(queue[1])
            dao.countAll(null, QUEUED) shouldBe 3
            dao.delete(queue[0]) shouldBe true
            dao.delete(queue[0]) shouldBe false
            dao.isQueued(queue[0]) shouldBe false
            dao.markReady(queue[0], "1-1", 10) shouldBe false
        }

        test("missing originals wait, and removed ones take their versions with them") {
            val (missing, removed) = addFiles("missing", "removed")
            dao.order(listOf(missing, removed), hd)
            db.execute("UPDATE media_link SET missing_since = 1 WHERE id = ?", missing.value)
            val next = dao.findNext(0).shouldNotBeNull()
            next.mediaLinkId shouldBe removed
            dao.findQueuedIds() shouldBe setOf(next.id)
            db.execute("DELETE FROM media_link WHERE id = ?", removed.value)
            dao.findNext(0) shouldBe null
            dao.findQueuedIds().shouldBeEmpty()
            dao.countAll(null, null) shouldBe 1
        }

        test("versions stay with a file that is moved, once for each quality") {
            val (old, new) = addFiles("old", "new")
            dao.order(listOf(old), hd)
            dao.order(listOf(new, old), sd)
            val ready = dao.findNext(0).shouldNotBeNull().id
            dao.markReady(ready, "5-7", 100) shouldBe true

            MediaLinkDao(db).mergeInto(old, new, RenamedTitle.KEEP) shouldBe true
            dao.findReady(new, "5-7") shouldBe mapOf(ready to hd)
            dao.findNext(0)?.run { mediaLinkId to quality } shouldBe (new to sd)
            dao.countAll(null, null) shouldBe 2
        }

        test("failed and unneeded versions are tried again when somebody orders them") {
            val (failed, unneeded, ready) = addFiles("failed", "unneeded", "ready")
            dao.order(listOf(failed, unneeded, ready), hd)
            val ids = dao.find(null, QUEUED, 0, 10).map { it.id }
            dao.markFailed(ids[0], "broken")
            dao.markUnneeded(ids[1])
            dao.markReady(ids[2], "5-7", 100) shouldBe true
            dao.countByState() shouldBe mapOf(FAILED to 1, UNNEEDED to 1, READY to 1)
            dao.find(null, FAILED, 0, 10).single().problem shouldBe "broken"
            dao.findNext(0) shouldBe null
            dao.fetchUsedBytes() shouldBe 100

            dao.order(listOf(failed, unneeded, ready), hd) shouldBe 2
            dao.find(null, QUEUED, 0, 10).map { it.id to it.problem } shouldBe listOf(ids[0] to null, ids[1] to null)
            dao.deleteAll(QUEUED)
            dao.countByState() shouldBe mapOf(READY to 1)
            dao.requeue(ids[2]) shouldBe true
            dao.fetchUsedBytes() shouldBe 0
            dao.requeue(ids[0]) shouldBe false
        }

        test("a version belongs to the file it was made from") {
            val (file) = addFiles("movie")
            dao.order(listOf(file), hd)
            val id = dao.findNext(0).shouldNotBeNull().id
            dao.findReady(file, "5-7") shouldBe emptyMap()
            dao.markReady(id, "5-7", 100)
            dao.findReady(file, "5-7") shouldBe mapOf(id to hd)
            dao.findReady(file, "6-7") shouldBe emptyMap()

            dao.findAllReady().single().scannedVersion shouldBe null
            setScanned(file, 6, 7)
            dao.findAllReady().single().run { fileVersion to scannedVersion } shouldBe ("5-7" to "6-7")
        }

        test("versions of a show, a season and an episode are found with their titles") {
            library.addShow("show", mapOf(1 to 2, 2 to 1))
            library.addMovie("movie")
            val user = library.addUser("user")
            val ids = files.findOfTitle(MetadataId("show"), ContentAccess.All, user).shouldNotBeNull()
            dao.order(ids, sd) shouldBe 3
            dao.order(addFiles("other"), sd)
            dao.countAll(MetadataId("show"), null) shouldBe 3
            dao.countAll(MetadataId("show-s1"), QUEUED) shouldBe 2
            dao.countAll(MetadataId("show-s1"), READY) shouldBe 0
            dao.countAll(MetadataId("movie"), null) shouldBe 0
            dao.find(MetadataId("show-s2e1"), null, 0, 10).single().run {
                title shouldBe "show-s2e1"
                showTitle shouldBe "show"
                listOf(season, episode) shouldBe listOf(2, 1)
                quality shouldBe sd
                state shouldBe QUEUED
            }
        }

        test("only what the user hasn't watched is chosen of a library") {
            val user = library.addUser("user")
            val watched = library.addMovie("watched")
            val movie = library.addMovie("movie")
            library.addMovie("without file", hasFile = false)
            library.addFile(library.addMovie("song", hasFile = false), descriptor = Descriptor.AUDIO)
            library.addExtra(movie)
            watchedMediaDao.markWatched(user, watched)
            files.findUnwatched(library.libraryId(MediaKind.MOVIE), ContentAccess.All, user) shouldBe listOf(fileOf(movie))
            val other = library.addUser("other")
            files.findUnwatched(library.libraryId(MediaKind.MOVIE), ContentAccess.All, other) shouldContainExactlyInAnyOrder
                listOf(fileOf(movie), fileOf(watched))
            files.findUnwatched(library.libraryId(MediaKind.TV), ContentAccess.All, user).shouldBeEmpty()
        }

        test("episodes follow each other, and a file with several is only chosen once") {
            val user = library.addUser("user")
            library.addShow("show", mapOf(1 to 3), hasFile = { _, episode -> episode == 3 })
            val double = library.addFile(listOf(MetadataId("show-s1e1"), MetadataId("show-s1e2")), MetadataId("show"))
            val expected = listOf(double, fileOf(MetadataId("show-s1e3")))
            val tv = library.libraryId(MediaKind.TV)
            files.findUnwatched(tv, ContentAccess.All, user) shouldBe expected
            files.findOfTitle(MetadataId("show-s1"), ContentAccess.All, user)?.toSet() shouldBe expected.toSet()
            watchedMediaDao.markWatched(user, MetadataId("show-s1e1"))
            files.findUnwatched(tv, ContentAccess.All, user) shouldBe expected
            watchedMediaDao.markWatched(user, MetadataId("show-s1e2"))
            files.findUnwatched(tv, ContentAccess.All, user) shouldBe expected.drop(1)
        }

        test("titles that the user can't see are unknown") {
            val user = library.addUser("user")
            val movie = library.addMovie("movie", minAge = 18)
            files.findOfTitle(movie, ContentAccess(maxAge = 12), user) shouldBe null
            files.findOfTitle(MetadataId("missing"), ContentAccess.All, user) shouldBe null
            files.findUnwatched(library.libraryId(MediaKind.MOVIE), ContentAccess(maxAge = 12), user).shouldBeEmpty()
        }
    })
