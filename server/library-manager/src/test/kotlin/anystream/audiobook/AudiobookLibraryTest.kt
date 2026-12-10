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
package anystream.audiobook

import anystream.db.AudiobookDao
import anystream.db.AudiobookFileDao
import anystream.db.AudiobookMark
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MusicFileDao
import anystream.db.TagsDao
import anystream.db.TestLibrary
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.pojos.toMediaLink
import anystream.metadata.core.MetadataImageStore
import anystream.models.ContentAccess
import anystream.models.Descriptor
import anystream.models.ImageType
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.UserId
import anystream.models.api.Audiobook
import anystream.models.api.AudiobookResponse
import anystream.music.CoverImages
import anystream.music.MusicCoverReader
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.mockk
import org.jooq.DSLContext
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.io.path.createDirectories
import kotlin.io.path.extension
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readText
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.minutes

class AudiobookLibraryTest :
    FunSpec({
        val db: DSLContext by bindTestDatabase()
        val fs by bindFileSystem()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val books by bindForTest({ AudiobookDao(db, TagsDao(db), mediaLinkDao) })
        val images by bindForTest({ MetadataImageStore(fs.getPath("/data"), db) })
        // By path, files take ten minutes.
        val tags = mutableMapOf<String, Map<String, String>>()
        val marks = mutableMapOf<String, List<AudiobookMark>>()
        val withPicture = mutableSetOf<String>()
        val library by bindForTest({
            val reader = mockk<AudiobookTagReader> {
                coEvery { read(any(), any()) } answers {
                    val file = firstArg<Path>()
                    val path = file.toString()
                    val isWholeBook = isWholeBook(file.extension)
                    val names = parseBookNames(secondArg(), file.nameWithoutExtension, isWholeBook)
                    tags[path]?.let { completeBook(it, names, isWholeBook, 10.minutes, marks[path].orEmpty(), path in withPicture) }
                }
            }
            val coverReader = mockk<MusicCoverReader> {
                coEvery { read(any()) } answers { firstArg<Path>().toString().encodeToByteArray() }
            }
            val dao = AudiobookFileDao(db, MusicFileDao(db))
            AudiobookLibrary(dao, mediaLinkDao, libraryDao, reader, CoverImages(images, coverReader), fs)
        })
        var libraryId = LibraryId("")
        var user = UserId("")

        beforeTest {
            tags.clear()
            marks.clear()
            withPicture.clear()
            libraryDao.insertDefaultLibraries()
            libraryId = libraryDao.fetchLibraries().first { it.mediaKind == MediaKind.AUDIOBOOK }.id
            fs.getPath("/books").createDirectories()
            libraryDao.insertDirectory(null, libraryId, "/books")
            user = TestLibrary(db).addUser("user")
        }

        suspend fun addFile(path: String): MediaLink {
            val file = fs.getPath("/books").resolve(path)
            file.parent.createDirectories()
            file.writeText(path)
            var directory = libraryDao.fetchDirectoryByPath("/books").shouldNotBeNull()
            fs.getPath("/books").relativize(file).toList().dropLast(1).forEach { folder ->
                val child = "${directory.filePath}/${folder.name}"
                directory = libraryDao.fetchDirectoryByPath(child) ?: libraryDao.insertDirectory(directory.id, libraryId, child)
            }
            val link = file.toMediaLink(MediaKind.AUDIOBOOK, Descriptor.AUDIO, directory.id)
            mediaLinkDao.insertLink(link)
            return link
        }

        /** Adds a file with these tags, or reads it again. */
        suspend fun add(
            path: String,
            vararg read: Pair<String, String>,
        ) {
            tags["/books/$path"] = read.toMap()
            val link = mediaLinkDao.findByFilePath("/books/$path") ?: addFile(path)
            library.add(link).shouldBeInstanceOf<AudiobookFileResult.Added>()
        }

        suspend fun all(): List<Audiobook> = books.findAll(libraryId, ContentAccess.All, user)

        suspend fun book(title: String): AudiobookResponse =
            books.find(all().single { it.title == title }.id, ContentAccess.All, user).shouldNotBeNull()

        suspend fun cover(title: String): String? = images.get(book(title).book.id, ImageType.POSTER)?.path?.readText()

        test("the files in a folder are a book, in whatever order they are read") {
            add("Author/Series/2 - Title (1999)/CD 2/01 - Three.mp3")
            add("Author/Series/2 - Title (1999)/CD 1/02 - Two.mp3")
            add("Author/Series/2 - Title (1999)/CD 1/01 - One.mp3")
            book("Title").run {
                listOf(book.authors, book.series, book.seriesPart, book.year) shouldBe listOf(listOf("Author"), "Series", "2", 1999)
                book.duration shouldBe 30.minutes
                parts.map { it.start } shouldBe listOf(ZERO, 10.minutes, 20.minutes)
                chapters.map { it.title } shouldBe listOf("One", "Two", "Three")
                // Clients are told about new and removed titles by these.
                mediaLinkDao.findByRootMetadataIds(listOf(book.id), ContentAccess.All).size shouldBe 3
            }
        }

        test("files next to each other can be books of their own") {
            marks["/books/Author/One.m4b"] = listOf(AudiobookMark(ZERO, "Start"), AudiobookMark(4.minutes, "End"))
            add("Author/One.m4b", "narrator" to "Reader")
            add("Author/Two.m4b")
            all().map { it.title } shouldBe listOf("One", "Two")
            book("One").run {
                book.narrators shouldBe listOf("Reader")
                chapters.map { it.title to it.start } shouldBe listOf("Start" to ZERO, "End" to 4.minutes)
            }
            // The same book again, which must not follow the first one.
            add("Author/One/1.mp3")
            all().map { it.title } shouldBe listOf("One", "One", "Two")
        }

        test("a position is kept when corrected tags make another book of the files") {
            add("a/1.mp3", "album" to "Titel")
            add("a/2.mp3", "album" to "Titel")
            val file = mediaLinkDao.findByFilePath("/books/a/2.mp3").shouldNotBeNull().id
            books.savePosition(user, file, 5.minutes, startsBook = true)

            add("a/1.mp3", "album" to "Title")
            all().map { it.title } shouldBe listOf("Titel", "Title")
            add("a/2.mp3", "album" to "Title")
            all().map { it.title } shouldBe listOf("Title")
            book("Title").book.progress?.position shouldBe 15.minutes
        }

        test("the cover is an image in the folder, or else inside of a file") {
            withPicture += "/books/a/1.mp3"
            add("a/1.mp3", "album" to "Title")
            cover("Title") shouldBe "/books/a/1.mp3"

            val image = fs.getPath("/books/a/cover.jpg").apply { writeText("image") }
            image.parent.setLastModifiedTime(FileTime.fromMillis(1))
            library.refreshCovers(libraryDao.fetchDirectoryByPath("/books").shouldNotBeNull())
            cover("Title") shouldBe "/books/a/cover.jpg"

            // It belongs to neither of them.
            fs
                .getPath("/books/Author")
                .createDirectories()
                .resolve("cover.jpg")
                .writeText("image")
            withPicture += "/books/Author/Two.m4b"
            add("Author/One.m4b")
            add("Author/Two.m4b")
            cover("Two") shouldBe "/books/Author/Two.m4b"
        }

        test("a file that was renamed or can't be read isn't added") {
            val link = addFile("a.mp3")
            library.add(link) shouldBe AudiobookFileResult.Unreadable
            tags["/books/a.mp3"] = emptyMap()
            db.execute("UPDATE media_link SET file_path = '/books/b.mp3'")
            library.add(link) shouldBe AudiobookFileResult.Outdated
            all().shouldBeEmpty()
            mediaLinkDao.findById(link.id)?.metadataId.shouldBeNull()
        }
    })
