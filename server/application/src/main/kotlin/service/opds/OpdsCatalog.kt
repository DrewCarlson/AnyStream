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
package anystream.service.opds

import anystream.db.BookDao
import anystream.db.LibraryDao
import anystream.db.MetadataDao
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.UserId
import anystream.models.api.Book
import anystream.service.search.SearchService
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.http.encodeURLParameter

private const val PAGE_SIZE = 50

/** Far more than there are, only so that the numbers stay valid. */
private const val MAX_PAGE = 100_000

class OpdsViewer(
    val userId: UserId,
    val access: ContentAccess,
)

/** The books and comics as feeds for reading apps, with only what the user can see. */
@SingleIn(ServerScope::class)
@Inject
class OpdsCatalog(
    private val libraryDao: LibraryDao,
    private val metadataDao: MetadataDao,
    private val bookDao: BookDao,
    private val searchService: SearchService,
) {
    suspend fun findRoot(viewer: OpdsViewer): OpdsFeed {
        val libraries = findLibraries(viewer.access)
        val folders = listOf(
            OpdsFolder("New", "$OPDS_PATH/new", hasBooks = true, text = "The books and comics that were added last"),
            OpdsFolder("Continue reading", "$OPDS_PATH/reading", hasBooks = true, text = "What you have begun in AnyStream"),
        )
        val content = libraries.singleOrNull()?.let(::createFolders)
            ?: libraries.map { OpdsFolder(it.name, it.path, text = "Books, authors and series") }
        return OpdsFeed("AnyStream", OPDS_PATH, folders + content)
    }

    suspend fun findNew(viewer: OpdsViewer): OpdsFeed =
        createBookFeed("New", "$OPDS_PATH/new", bookDao.findRecentBooks(PAGE_SIZE, viewer.access, viewer.userId), viewer)

    suspend fun findReading(viewer: OpdsViewer): OpdsFeed {
        val books = bookDao.findCurrentlyReading(PAGE_SIZE, viewer.access, viewer.userId)
        return createBookFeed("Continue reading", "$OPDS_PATH/reading", books, viewer)
    }

    suspend fun search(
        query: String,
        viewer: OpdsViewer,
    ): OpdsFeed {
        val books = if (query.isBlank()) {
            emptyList()
        } else {
            searchService.search(query, PAGE_SIZE, viewer.access, viewer.userId).books
        }
        return createBookFeed("Search: $query", "$OPDS_PATH/search?q=${query.encodeURLParameter()}", books, viewer)
    }

    /** Null when the user can't see it, or when it has no books. The same applies to the others below. */
    suspend fun findLibrary(
        libraryId: LibraryId,
        access: ContentAccess,
    ): OpdsFeed? = findBookLibrary(libraryId, access)?.let { OpdsFeed(it.name, it.path, createFolders(it)) }

    /** The books of an [author] as in [findAuthors], of a [series], or all. */
    suspend fun findBooks(
        libraryId: LibraryId,
        viewer: OpdsViewer,
        page: Int,
        author: String? = null,
        series: String? = null,
    ): OpdsFeed? {
        val library = findBookLibrary(libraryId, viewer.access) ?: return null
        val number = page.coerceIn(1, MAX_PAGE)
        val offset = (number - 1) * PAGE_SIZE
        if (author != null) {
            val ids = metadataDao
                .findLibraryTitles(MediaType.BOOK, libraryId, viewer.access)
                .filter { it.sortArtist == author }
                .map { it.id }
            val books = bookDao.findBooksById(ids.drop(offset).take(PAGE_SIZE), viewer.userId)
            val path = "${library.path}/books?author=${author.encodeURLParameter()}"
            return createBookFeed(books.firstOrNull()?.author ?: author, path, books, viewer, number, ids.size)
        }
        val response = bookDao.findBooks(libraryId, viewer.access, viewer.userId, series = series, limit = PAGE_SIZE, offset = offset)
        val path = "${library.path}/books" + series?.let { "?series=${it.encodeURLParameter()}" }.orEmpty()
        return createBookFeed(series ?: library.name, path, response.books, viewer, number, response.total)
    }

    suspend fun findAuthors(
        libraryId: LibraryId,
        viewer: OpdsViewer,
        page: Int,
    ): OpdsFeed? {
        val library = findBookLibrary(libraryId, viewer.access) ?: return null
        val number = page.coerceIn(1, MAX_PAGE)
        val authors = metadataDao
            .findLibraryTitles(MediaType.BOOK, libraryId, viewer.access, LibraryQuery(LibrarySort.ARTIST))
            .filterNot { it.sortArtist.isNullOrEmpty() }
            .groupBy { it.sortArtist.orEmpty() }
            .entries
            .toList()
        val shown = authors.drop((number - 1) * PAGE_SIZE).take(PAGE_SIZE)
        val names = bookDao.findBooksById(shown.map { (_, titles) -> titles.first().id }, viewer.userId).associate { it.id to it.author }
        val folders = shown.map { (key, titles) ->
            OpdsFolder(
                title = names[titles.first().id] ?: key,
                path = "${library.path}/books?author=${key.encodeURLParameter()}",
                hasBooks = true,
                text = countBooks(titles.size),
            )
        }
        return createPage("Authors", "${library.path}/authors", folders, hasBooks = false, page = number, total = authors.size)
    }

    suspend fun findSeries(
        libraryId: LibraryId,
        viewer: OpdsViewer,
        page: Int,
    ): OpdsFeed? {
        val library = findBookLibrary(libraryId, viewer.access) ?: return null
        val number = page.coerceIn(1, MAX_PAGE)
        val response = bookDao.findSeries(libraryId, viewer.access, limit = PAGE_SIZE, offset = (number - 1) * PAGE_SIZE)
        val folders = response.series.map { series ->
            OpdsFolder(
                title = series.name,
                path = "${library.path}/books?series=${series.name.encodeURLParameter()}",
                hasBooks = true,
                text = countBooks(series.bookCount),
                coverId = series.coverId,
            )
        }
        return createPage("Series", "${library.path}/series", folders, hasBooks = false, page = number, total = response.total)
    }

    private suspend fun findLibraries(access: ContentAccess): List<Library> =
        libraryDao
            .fetchLibraries()
            .filter { it.mediaKind == MediaKind.BOOK && access.allowsLibrary(it.id) }
            .sortedBy { it.name.lowercase() }

    private suspend fun findBookLibrary(
        libraryId: LibraryId,
        access: ContentAccess,
    ): Library? = findLibraries(access).find { it.id == libraryId }

    private fun createFolders(library: Library): List<OpdsFolder> =
        listOf(
            OpdsFolder("All books", "${library.path}/books", hasBooks = true, text = "From A to Z"),
            OpdsFolder("Authors", "${library.path}/authors"),
            OpdsFolder("Series", "${library.path}/series"),
        )

    private suspend fun createBookFeed(
        title: String,
        path: String,
        books: List<Book>,
        viewer: OpdsViewer,
        page: Int = 1,
        total: Int = books.size,
    ): OpdsFeed {
        val ids = books.map(Book::id)
        val files = bookDao.findFiles(ids, viewer.access)
        val metadata = metadataDao.findAllByIds(ids).associateBy { it.id }
        val entries = books.mapNotNull { book ->
            val details = metadata[book.id] ?: return@mapNotNull null
            files[book.id]?.let { OpdsBook(book, it, details.overview.orEmpty(), details.updatedAt) }
        }
        return createPage(title, path, entries, hasBooks = true, page = page, total = total)
    }

    private fun createPage(
        title: String,
        path: String,
        entries: List<OpdsEntry>,
        hasBooks: Boolean,
        page: Int,
        total: Int,
    ): OpdsFeed {
        fun pathOf(number: Int) = path + (if ('?' in path) "&" else "?") + "page=$number"
        return OpdsFeed(
            title = title,
            path = if (page == 1) path else pathOf(page),
            entries = entries,
            hasBooks = hasBooks,
            previousPath = if (page > 1) pathOf(page - 1) else null,
            nextPath = if (page * PAGE_SIZE < total) pathOf(page + 1) else null,
        )
    }

    private fun countBooks(count: Int) = if (count == 1) "1 book" else "$count books"

    private val Library.path: String get() = "$OPDS_PATH/libraries/${id.value}"
}
