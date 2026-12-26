/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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

import anystream.db.tables.references.AUDIOBOOK_STATE
import anystream.models.ContentAccess
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.Audiobook
import anystream.models.api.AudiobookResponse
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class AudiobookDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val dao by bindForTest({ AudiobookDao(db, TagsDao(db), MediaLinkDao(db)) })
        var user = UserId("")

        beforeTest { user = library.addUser("user") }

        fun List<Audiobook>.ids() = map { it.id.value }

        suspend fun read(
            id: MetadataId,
            userId: UserId = user,
        ): AudiobookResponse = dao.find(id, ContentAccess.All, userId).shouldNotBeNull()

        suspend fun inProgress(userId: UserId = user) = dao.findInProgress(userId, ContentAccess.All, limit = 10).ids()

        test("the position in a file is one in the whole book, for each user") {
            val other = library.addUser("other")
            val book = library.addAudiobook("book", files = 3)
            val (first, second, last) = read(book).parts.map { it.mediaLinkId }
            read(book).parts.map { it.start } shouldBe listOf(ZERO, 60.minutes, 120.minutes)
            read(book).book.progress.shouldBeNull()

            // Only listening for a moment doesn't start a book.
            dao.savePosition(user, second, 1.seconds, startsBook = false) shouldBe false
            dao.savePosition(user, second, 10.minutes, startsBook = true) shouldBe true
            read(book).book.progress?.position shouldBe 70.minutes
            dao.findPosition(user, second) shouldBe 10.minutes
            dao.findPosition(user, first).shouldBeNull()
            inProgress() shouldBe listOf("book")

            // The next file follows at its start.
            dao.savePosition(user, last, ZERO, startsBook = false) shouldBe true
            read(book).book.progress?.position shouldBe 120.minutes
            dao.findPosition(user, second).shouldBeNull()

            read(book, other).book.progress.shouldBeNull()
            inProgress(other).shouldBeEmpty()
        }

        test("a book is finished shortly before its end, and can be started again") {
            val book = library.addAudiobook("book", files = 2)
            val last = read(book).parts.last()
            dao.savePosition(user, last.mediaLinkId, last.duration - 2.minutes, startsBook = true)
            read(book).book.progress?.isFinished shouldBe false
            dao.savePosition(user, last.mediaLinkId, last.duration - 30.seconds, startsBook = false)
            read(book).book.progress?.isFinished shouldBe true
            inProgress().shouldBeEmpty()

            dao.setFinished(user, book, isFinished = false)
            read(book).book.progress.shouldBeNull()
            dao.setFinished(user, book, isFinished = true)
            read(book).book.progress?.isFinished shouldBe true
        }

        test("the speed is kept for each book, also before it is started and after it was finished") {
            val book = library.addAudiobook("book")
            val other = library.addAudiobook("other")
            read(book).speed shouldBe 1f
            dao.saveSpeed(user, book, 1.3f)
            read(book).run {
                speed shouldBe 1.3f
                this.book.progress.shouldBeNull()
            }
            inProgress().shouldBeEmpty()
            dao.savePosition(user, read(book).parts.single().mediaLinkId, 5.minutes, startsBook = true)
            dao.setFinished(user, book, isFinished = true)
            read(book).speed shouldBe 1.3f
            read(other).speed shouldBe 1f
        }

        test("what was played last comes first") {
            mapOf("a" to 2, "b" to 3, "c" to 1).forEach { (id, day) ->
                val book = library.addAudiobook(id)
                dao.savePosition(user, read(book).parts.single().mediaLinkId, 5.minutes, startsBook = true)
                db.execute("UPDATE audiobook_state SET updated_at = ? WHERE metadata_id = ?", "2026-01-0${day}T00:00:00Z", id)
            }
            inProgress() shouldBe listOf("b", "a", "c")
            dao.findInProgress(user, ContentAccess.All, limit = 1).ids() shouldBe listOf("b")
        }

        test("chapters are inside of the files, or else the files") {
            val files = library.addAudiobook("files", files = 2)
            read(files).chapters.map { it.title to it.start } shouldBe listOf("1" to ZERO, "2" to 60.minutes)
            read(library.addAudiobook("single")).chapters.shouldBeEmpty()

            val marks = listOf(AudiobookMark(ZERO, "One"), AudiobookMark(20.minutes))
            val inside = library.addAudiobook("inside", files = 2, tags = AudiobookTags("inside", chapters = marks))
            read(inside).chapters.map { Triple(it.title, it.start, it.duration) } shouldBe listOf(
                Triple("One", ZERO, 20.minutes),
                Triple(null, 20.minutes, 40.minutes),
                Triple("One", 60.minutes, 20.minutes),
                Triple(null, 80.minutes, 40.minutes),
            )
        }

        test("users only see the books that they can") {
            library.addAudiobook("shown", minAge = 6)
            library.addAudiobook("\u00c0", minAge = 6)
            library.addAudiobook("adult", minAge = 18)
            library.addAudiobook("other", minAge = 6, directory = library.addDirectory(MediaKind.AUDIOBOOK))
            val libraryId = library.libraryId(MediaKind.AUDIOBOOK)
            val access = ContentAccess(setOf(libraryId), maxAge = 12)

            dao.findAll(libraryId, access, user).ids() shouldBe listOf("\u00c0", "shown")
            dao.findAll(libraryId, ContentAccess.All, user).ids() shouldBe listOf("\u00c0", "adult", "shown")
            listOf("adult", "other", "missing").forEach { dao.find(MetadataId(it), access, user).shouldBeNull() }
            val ids = listOf("other", "shown", "adult").map(::MetadataId)
            dao.findByIds(ids, access, user).ids() shouldBe listOf("shown")
            dao.findByIds(ids, ContentAccess.All, userId = null).ids() shouldBe listOf("other", "shown", "adult")
        }

        test("a position follows a file that is replaced by its copy in another book") {
            val other = library.addUser("other")
            val old = read(library.addAudiobook("old")).parts.single().mediaLinkId
            val copy = library.addAudiobook("copy")
            val new = read(copy).parts.single().mediaLinkId
            listOf(user, other).forEach { dao.savePosition(it, old, 5.minutes, startsBook = true) }
            dao.savePosition(other, new, 7.minutes, startsBook = true)

            MediaLinkDao(db).mergeInto(old, new, RenamedTitle.FORGET) shouldBe true
            read(copy).book.progress?.position shouldBe 5.minutes
            read(copy, other).book.progress?.position shouldBe 7.minutes
            // Nothing is left of the old book that could be found for this file.
            db.fetchCount(AUDIOBOOK_STATE) shouldBe 2
        }

        test("the later position counts when both books were started") {
            val old = read(library.addAudiobook("old")).parts.single().mediaLinkId
            val copy = library.addAudiobook("copy")
            val new = read(copy).parts.single().mediaLinkId
            dao.savePosition(user, new, 7.minutes, startsBook = true)
            dao.savePosition(user, old, 5.minutes, startsBook = true)
            db.execute("UPDATE audiobook_state SET updated_at = '2026-01-01T00:00:00Z' WHERE metadata_id = ?", copy.value)

            MediaLinkDao(db).mergeInto(old, new, RenamedTitle.FORGET) shouldBe true
            read(copy).book.progress?.position shouldBe 5.minutes
            db.fetchCount(AUDIOBOOK_STATE) shouldBe 1
        }

        test("a position moves into a book that only has a speed") {
            val old = read(library.addAudiobook("old")).parts.single().mediaLinkId
            val copy = library.addAudiobook("copy")
            val new = read(copy).parts.single().mediaLinkId
            dao.savePosition(user, old, 5.minutes, startsBook = true)
            dao.saveSpeed(user, copy, 2f)

            MediaLinkDao(db).mergeInto(old, new, RenamedTitle.FORGET) shouldBe true
            read(copy).book.progress?.position shouldBe 5.minutes
        }

        test("a position doesn't move into another file of the book") {
            val (first, second) = read(library.addAudiobook("book", files = 2)).parts.map { it.mediaLinkId }
            dao.savePosition(user, first, 10.minutes, startsBook = true)
            MediaLinkDao(db).movePositions(first, second)
            dao.findPosition(user, second).shouldBeNull()
            dao.findPosition(user, first) shouldBe 10.minutes
        }

        test("a book whose file is gone starts again, but keeps its speed") {
            val book = library.addAudiobook("book", files = 2)
            val last = read(book).parts.last().mediaLinkId
            dao.savePosition(user, last, 5.minutes, startsBook = true)
            dao.saveSpeed(user, book, 2f)
            db.execute("DELETE FROM media_link WHERE id = ?", last.value)
            read(book).run {
                this.book.progress.shouldBeNull()
                this.book.duration shouldBe 60.minutes
                speed shouldBe 2f
            }
        }

        test("the next book of a series follows the finished one") {
            listOf("1", "2", "10").forEach { part ->
                library.addAudiobook("book $part", tags = AudiobookTags("book $part", listOf("a"), series = "Series", seriesPart = part))
            }
            read(MetadataId("book 2")).series.ids() shouldBe listOf("book 1", "book 2", "book 10")
            inProgress().shouldBeEmpty()
            dao.setFinished(user, MetadataId("book 2"), isFinished = true)
            inProgress() shouldBe listOf("book 10")
            read(MetadataId("book 2")).nextInSeries?.id shouldBe MetadataId("book 10")
        }

        test("the list of a library has what it can be filtered by") {
            val tags = AudiobookTags("book", listOf("a"), genres = listOf("Fantasy"), language = "deu")
            val book = library.addAudiobook("book", tags = tags)
            UserRatingDao(db).set(user, book, 9, ContentAccess.All) shouldBe true
            dao.findAll(library.libraryId(MediaKind.AUDIOBOOK), ContentAccess.All, user).single().run {
                genres.map { it.name } shouldBe listOf("Fantasy")
                language shouldBe "deu"
                userRating shouldBe 9
            }
        }
    })
