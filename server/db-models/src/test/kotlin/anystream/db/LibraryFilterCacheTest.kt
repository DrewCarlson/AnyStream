/*
 * AnyStream
 * Copyright (C) 2022 AnyStream Maintainers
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
import anystream.models.LibraryFilters
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.TagType
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.kotest.matchers.types.shouldNotBeSameInstanceAs
import org.jooq.impl.DSL
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class LibraryFilterCacheTest :
    FunSpec({
        val db by bindTestDatabase()

        test("filters are kept until a title changes") {
            val time = TestTimeSource()
            val changes = TitleChanges(time)
            val changed = DSL.using(db.configuration().derive(changes))
            val library = TestLibrary(changed)
            val tagsDao = TagsDao(changed)
            val cache = LibraryFilterCache(MetadataDao(changed), changes)
            val movies = library.libraryId(MediaKind.MOVIE)
            library.addMovie("movie")

            suspend fun find(access: ContentAccess = ContentAccess.All): LibraryFilters = cache.find(MediaType.MOVIE, movies, access)

            // What was just written may not be visible yet.
            find() shouldNotBeSameInstanceAs find()
            time += 6.seconds
            val first = find()
            find() shouldBeSameInstanceAs first
            find(ContentAccess(setOf(movies), maxAge = 12)) shouldNotBeSameInstanceAs first

            tagsDao.insertMetadataGenreLink(MetadataId("movie"), tagsDao.insertTag("Drama", TagType.GENRE, null))
            find().genres.map { it.name } shouldBe listOf("Drama")
            time += 6.seconds
            val second = find()
            find() shouldBeSameInstanceAs second
            time += 11.minutes
            find() shouldNotBeSameInstanceAs second
        }

        test("another language of a book changes the filters") {
            val time = TestTimeSource()
            val changes = TitleChanges(time)
            val changed = DSL.using(db.configuration().derive(changes))
            val library = TestLibrary(changed)
            val files = BookFileDao(changed)
            val cache = LibraryFilterCache(MetadataDao(changed), changes)
            val book = library.addBook("book")
            val info = files.findFiles(book).single().second

            suspend fun languages() = cache.find(MediaType.BOOK, library.libraryId(MediaKind.BOOK), ContentAccess.All).audioLanguages

            files.update(book, "book", info.copy(language = "deu"))
            time += 6.seconds
            languages() shouldBe listOf("deu")
            changed.execute("UPDATE book_title SET language = 'fra'")
            languages() shouldBe listOf("fra")
        }

        test("only changes of titles and files count") {
            val changes = TitleChanges()
            val changed = DSL.using(db.configuration().derive(changes))
            val library = TestLibrary(changed)
            library.addMovie("movie")
            val version = changes.version
            library.addUser("user")
            MetadataDao(changed).findLibraryFilters(MediaType.MOVIE, library.libraryId(MediaKind.MOVIE), ContentAccess.All)
            changes.version shouldBe version
        }
    })
