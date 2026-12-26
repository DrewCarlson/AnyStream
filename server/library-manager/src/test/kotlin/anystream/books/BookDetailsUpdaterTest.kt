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
package anystream.books

import anystream.audiobook.AudiobookLibrary
import anystream.commands.WorkerOutcome
import anystream.db.AudiobookDao
import anystream.db.AudiobookFileDao
import anystream.db.AudiobookTags
import anystream.db.BookDao
import anystream.db.BookDetailsDao
import anystream.db.BookFileDao
import anystream.db.BookInfo
import anystream.db.LOOK_UP_BOOKS_SETTING
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.SettingsDao
import anystream.db.TagsDao
import anystream.db.TestLibrary
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_FIELD_SOURCE
import anystream.db.tables.references.SETTING
import anystream.metadata.core.DatabaseSettingsLookup
import anystream.metadata.core.EditResult
import anystream.metadata.core.MetadataEditor
import anystream.metadata.core.MetadataImageStore
import anystream.metadata.core.MetadataWriter
import anystream.metadata.core.RefreshCadence
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageBytes
import anystream.metadata.providers.openlibrary.OpenLibraryAuthor
import anystream.metadata.providers.openlibrary.OpenLibraryBook
import anystream.metadata.providers.wire.BookCatalog
import anystream.metadata.providers.wire.BookNotReadyException
import anystream.models.ContentAccess
import anystream.models.ImageType
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.BookFormat
import anystream.models.api.BookMatch
import anystream.models.api.MediaField
import anystream.music.CoverImages
import anystream.music.MatchResult
import anystream.music.MusicCoverReader
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

private val USER = UserId("user")

private val found = OpenLibraryBook("OL1W", "From the internet", listOf("Fantasy"), 1965, coverId = 5, authorIds = listOf("OL1A"))

class BookDetailsUpdaterTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()
        val metadataDao by bindForTest({ MetadataDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val library by bindForTest({ TestLibrary(db) })
        val details by bindForTest({ BookDetailsDao(db) })
        val images by bindForTest({ MetadataImageStore(fs.getPath("/data"), db) })
        val coverReader = mockk<MusicCoverReader> { coEvery { read(any()) } answers { firstArg<Path>().readBytes() } }
        val authorImages by bindForTest({ BookAuthorImages(fs.getPath("/data"), coverReader, details) })
        val catalog = mockk<BookCatalog>()
        val updater by bindForTest({
            val libraryDao = LibraryDao(db)
            val bookFiles = BookFileDao(db)
            val audiobookFiles = AudiobookFileDao(db)
            BookDetailsUpdater(
                dao = details,
                metadataDao = metadataDao,
                bookFiles = bookFiles,
                settings = SettingsDao(db),
                catalog = catalog,
                books = BookLibrary(bookFiles, mediaLinkDao, libraryDao, mockk(), images, coverReader, fs),
                audiobooks = AudiobookLibrary(audiobookFiles, mediaLinkDao, libraryDao, mockk(), CoverImages(images, coverReader), fs),
                images = images,
                coverReader = coverReader,
                authorImages = authorImages,
            )
        })

        suspend fun lookUpBooks(isEnabled: Boolean) {
            db
                .update(SETTING)
                .set(SETTING.VALUE, "$isEnabled")
                .where(SETTING.KEY.eq(LOOK_UP_BOOKS_SETTING))
                .executeAsync()
                .await()
        }

        beforeTest {
            library.addUser(USER.value)
            lookUpBooks(true)
            clearMocks(catalog)
            coEvery { catalog.findBook(any(), any(), any()) } returns found
            coEvery { catalog.getBook("OL1W") } returns found
            coEvery { catalog.getAuthor("OL1A") } returns OpenLibraryAuthor("Ann Writer", "She writes.", 7)
            coEvery { catalog.loadCover(5) } returns "cover".encodeToByteArray()
            coEvery { catalog.loadAuthorPicture(7) } returns "photo".encodeToByteArray()
        }

        val info = BookInfo(BookFormat.EPUB, "The Title", "Ann Writer")

        suspend fun store(
            id: MetadataId,
            info: BookInfo,
        ) = BookFileDao(db).run {
            save(findFiles(id).single().first, info)
            update(id, "key", info)
        }

        suspend fun addBook(info: BookInfo): MetadataId = library.addBook("a").also { store(it, info) }

        suspend fun update(id: MetadataId) = updater.update(metadataDao.find(id).shouldNotBeNull())

        suspend fun book(id: MetadataId) =
            BookDao(db, metadataDao, TagsDao(db), mediaLinkDao).findBook(id, ContentAccess.All, USER).shouldNotBeNull()

        suspend fun nextLookup(id: MetadataId): Long? =
            db
                .select(METADATA.NEXT_REFRESH_AT)
                .from(METADATA)
                .where(METADATA.ID.eq(id))
                .fetchAsync()
                .await()
                .single()
                .value1()

        test("the gaps of a book are filled") {
            val id = addBook(info)
            update(id).shouldBeNull()
            book(id).run {
                description shouldBe "From the internet"
                genres.map { it.name } shouldBe listOf("Fantasy")
                book.year shouldBe 1965
                book.coverId shouldBe id
                aboutAuthors.single().run { listOf(name, biography, hasPicture) } shouldBe listOf("Ann Writer", "She writes.", true)
                detailsUrl shouldBe "https://openlibrary.org/works/OL1W"
            }
            details.findVisiblePicture("OL1A", ContentAccess.All) shouldBe 7
            details.findVisiblePicture("OL1A", ContentAccess(libraryIds = emptySet())).shouldBeNull()
            authorImages.find("OL1A", 7)?.readText() shouldBe "photo"
            nextLookup(id).shouldNotBeNull()
        }

        test("what the files tell stays, also after they were read again") {
            val own = info.copy(year = 1999, genres = listOf("Own"), description = "From the file", isbn = "9780441013593")
            val id = addBook(own)
            images.save(
                id,
                ImageType.POSTER,
                ProviderImageBytes("own".encodeToByteArray(), "image/jpeg"),
                ProviderId("book"),
                sourceUrl = null,
            )
            update(id)
            coVerify { catalog.findBook("The Title", "Ann Writer", "9780441013593") }
            coVerify(exactly = 0) { catalog.loadCover(any()) }
            book(id).run {
                description shouldBe "From the file"
                genres.map { it.name } shouldBe listOf("Own")
                book.year shouldBe 1999
            }
            store(id, own.copy(description = ""))
            book(id).description shouldBe "From the internet"
        }

        test("an audiobook is filled as well") {
            val id = library.addAudiobook("a", tags = AudiobookTags("The Title", listOf("Ann Writer"), year = 2001, isbn = "9780441013593"))
            update(id)
            coVerify { catalog.findBook("The Title", "Ann Writer", "9780441013593") }
            AudiobookDao(db, TagsDao(db), mediaLinkDao).find(id, ContentAccess.All, USER).shouldNotBeNull().run {
                overview shouldBe "From the internet"
                book.year shouldBe 2001
                aboutAuthors.map { it.name } shouldBe listOf("Ann Writer")
            }
        }

        test("a known book is only searched again when its names change") {
            val id = addBook(info)
            update(id)
            update(id)
            coVerify(exactly = 1) { catalog.findBook(any(), any(), any()) }
            coVerify(exactly = 1) { catalog.getAuthor(any()) }

            store(id, info.copy(title = "Other"))
            nextLookup(id).shouldBeNull()
            update(id)
            coVerify(exactly = 1) { catalog.findBook("Other", "Ann Writer", null) }
        }

        test("the picture of a known author is loaded again after it was deleted") {
            val id = addBook(info)
            update(id)
            authorImages.find("OL1A", 7).shouldNotBeNull().deleteExisting()
            update(id)
            authorImages.find("OL1A", 7)?.readText() shouldBe "photo"
        }

        test("a description that a user has written stays, also when it is empty") {
            val id = addBook(info)
            db
                .insertInto(METADATA_FIELD_SOURCE)
                .set(METADATA_FIELD_SOURCE.METADATA_ID, id)
                .set(METADATA_FIELD_SOURCE.FIELD_NAME, "overview")
                .set(METADATA_FIELD_SOURCE.PROVIDER_ID, "user")
                .set(METADATA_FIELD_SOURCE.REVISION, 1)
                .set(METADATA_FIELD_SOURCE.UPDATED_AT, 0L)
                .set(METADATA_FIELD_SOURCE.LOCKED, true)
                .executeAsync()
                .await()
            update(id)
            book(id).run {
                description shouldBe ""
                genres.map { it.name } shouldBe listOf("Fantasy")
            }
        }

        test("nothing is asked for comics or when it is turned off") {
            update(addBook(info.copy(format = BookFormat.COMIC)))
            lookUpBooks(false)
            update(library.addBook("Book"))
            coVerify(exactly = 0) { catalog.findBook(any(), any(), any()) }
        }

        test("a book is looked up later when the server can't be reached or doesn't know it") {
            val id = addBook(info)
            coEvery { catalog.findBook(any(), any(), any()) } throws IOException("No connection")
            update(id).shouldBeInstanceOf<WorkerOutcome.Failure.ProviderFailure>()
            nextLookup(id).shouldBeNull()
            details.find(id).shouldBeNull()

            coEvery { catalog.findBook(any(), any(), any()) } throws BookNotReadyException(20.seconds)
            update(id).shouldBeNull()
            val soon = nextLookup(id).shouldNotBeNull()

            coEvery { catalog.findBook(any(), any(), any()) } returns null
            update(id).shouldBeNull()
            nextLookup(id).shouldNotBeNull() shouldBeGreaterThan soon
            book(id).detailsUrl.shouldBeNull()
        }

        test("what a user chooses comes before the files and stays") {
            lookUpBooks(false)
            val own = info.copy(title = "Teh Title", author = "Unknown", description = "From the file")
            val id = addBook(own)
            val match = BookMatch("OL1W", "The Title", listOf("Ann Writer"))
            updater.choose(metadataDao.find(id).shouldNotBeNull(), match) shouldBe MatchResult.DONE
            repeat(2) {
                book(id).run {
                    listOf(book.title, book.author, description) shouldBe listOf("The Title", "Ann Writer", "From the internet")
                    book.coverId shouldBe id
                }
                lookUpBooks(true)
                update(id).shouldBeNull()
                store(id, own)
            }
            coVerify(exactly = 0) { catalog.findBook(any(), any(), any()) }

            coEvery { catalog.findBook(any(), any(), any()) } returns null
            updater.choose(metadataDao.find(id).shouldNotBeNull(), match = null) shouldBe MatchResult.DONE
            coVerify { catalog.findBook("Teh Title", "Unknown", null) }
            book(id).run { book.title to description } shouldBe ("Teh Title" to "From the file")
        }

        test("the cover of a wrong work goes away with it, unless the user chose it too") {
            coEvery { catalog.findBook(any(), any(), any()) } returns null
            val id = addBook(info)
            val match = BookMatch("OL1W", "Wrong", emptyList())

            suspend fun reset() = updater.choose(metadataDao.find(id).shouldNotBeNull(), match = null) shouldBe MatchResult.DONE
            updater.choose(metadataDao.find(id).shouldNotBeNull(), match) shouldBe MatchResult.DONE
            val cover = images.findAll(id, ImageType.POSTER).single()
            reset()
            images.findAll(id, ImageType.POSTER) shouldBe emptyList()
            cover.path.exists() shouldBe false

            updater.choose(metadataDao.find(id).shouldNotBeNull(), match) shouldBe MatchResult.DONE
            images.select(id, ImageType.POSTER, cover.hash) shouldBe true
            reset()
            images.findAll(id, ImageType.POSTER).single().hash shouldBe cover.hash
        }

        test("a match is reset when nobody answers, and looked up later") {
            for (error in listOf(BookNotReadyException(20.seconds), IOException("No connection"))) {
                val id = library.addBook("$error").also { store(it, info) }
                updater.choose(metadataDao.find(id).shouldNotBeNull(), BookMatch("OL1W", "Wrong", emptyList())) shouldBe MatchResult.DONE
                coEvery { catalog.findBook(any(), any(), any()) } throws error
                updater.choose(metadataDao.find(id).shouldNotBeNull(), match = null) shouldBe MatchResult.LATER
                book(id).book.title shouldBe "The Title"
                nextLookup(id).shouldNotBeNull() shouldBeLessThan (Clock.System.now() + 1.hours).toEpochMilliseconds()
            }
        }

        test("a match is kept until its details can be loaded, also when other books aren't looked up") {
            lookUpBooks(false)
            for (error in listOf(BookNotReadyException(20.seconds), IOException("No connection"))) {
                val id = library.addBook("$error").also { store(it, info) }
                coEvery { catalog.getBook("OL1W") } throws error
                val match = BookMatch("OL1W", "Right", listOf("Bob"))
                updater.choose(metadataDao.find(id).shouldNotBeNull(), match) shouldBe MatchResult.LATER
                book(id).run { listOf(book.title, book.author, description) } shouldBe listOf("Right", "Bob", "")
                details.isLookupRequested(id) shouldBe true

                coEvery { catalog.getBook("OL1W") } returns found
                update(id).shouldBeNull()
                book(id).run { listOf(book.title, description) } shouldBe listOf("Right", "From the internet")
                book(id).book.coverId shouldBe id
                details.isLookupRequested(id) shouldBe false
            }
        }

        test("a match stays when its author or cover can't be loaded, and both follow later") {
            lookUpBooks(false)
            val id = addBook(info)
            coEvery { catalog.getAuthor("OL1A") } throws IOException("No connection")
            coEvery { catalog.loadCover(5) } returns null
            updater.choose(metadataDao.find(id).shouldNotBeNull(), BookMatch("OL1W", "Right", emptyList())) shouldBe MatchResult.DONE
            book(id).run { book.title to description } shouldBe ("Right" to "From the internet")
            details.isLookupRequested(id) shouldBe true

            coEvery { catalog.getAuthor("OL1A") } returns OpenLibraryAuthor("Ann Writer", "She writes.", 7)
            coEvery { catalog.loadCover(5) } returns "cover".encodeToByteArray()
            update(id)
            book(id).run { aboutAuthors.map { it.name } to book.coverId } shouldBe (listOf("Ann Writer") to id)
            details.isLookupRequested(id) shouldBe false
        }

        test("a match that is chosen while the book is looked up stays") {
            val id = addBook(info)
            val isAsked = CompletableDeferred<Unit>()
            val answer = CompletableDeferred<Unit>()
            coEvery { catalog.findBook(any(), any(), any()) } coAnswers {
                isAsked.complete(Unit)
                answer.await()
                found.copy(workId = "OL2W")
            }
            coroutineScope {
                launch { update(id) }
                isAsked.await()
                launch { updater.choose(metadataDao.find(id).shouldNotBeNull(), BookMatch("OL1W", "Chosen", emptyList())) }
                yield()
                answer.complete(Unit)
            }
            details.find(id).shouldNotBeNull().run { workId to isChosen } shouldBe ("OL1W" to true)
        }

        test("a book is looked up with the names and the ISBN that a user has entered") {
            val id = addBook(info)
            val editor = MetadataEditor(db, MetadataWriter(db, RefreshCadence(DatabaseSettingsLookup(db))))
            update(id)
            val changes = mapOf(MediaField.TITLE to "Mine", MediaField.ISBN to "978-0-441-01359-3")
            editor.edit(metadataDao.find(id).shouldNotBeNull(), changes) shouldBe EditResult.Changed
            nextLookup(id).shouldBeNull()
            update(id)
            coVerify { catalog.findBook("Mine", "Ann Writer", "9780441013593") }
            book(id).book.title shouldBe "Mine"
        }
    })
