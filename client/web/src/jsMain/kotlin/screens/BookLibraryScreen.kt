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
package anystream.screens

import androidx.compose.runtime.*
import anystream.LocalAnyStreamClient
import anystream.client.LibrarySelection
import anystream.components.CardImage
import anystream.components.CardLink
import anystream.components.ContextMenuState
import anystream.components.LibraryControls
import anystream.components.PosterCard
import anystream.components.WithLetters
import anystream.components.rememberContextMenuState
import anystream.models.Library
import anystream.models.LibraryFilters
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.MediaKind
import anystream.models.UserId
import anystream.models.api.Book
import anystream.models.api.BookSeries
import anystream.models.api.Notification
import anystream.presentation.books.bookCountLabel
import anystream.presentation.books.mediaState
import anystream.presentation.books.progressLabel
import anystream.presentation.books.seriesLabel
import anystream.state.LibraryPage
import anystream.state.LibraryTitles
import anystream.state.keepSelection
import anystream.state.rememberLibraryAddress
import anystream.util.SERIES
import anystream.util.isFiltered
import anystream.util.parseLibraryQuery
import anystream.util.seriesName
import anystream.util.seriesUrl
import anystream.util.showsSeries
import anystream.util.toAddressQuery
import anystream.util.withoutFilters
import app.softwork.routingcompose.Router
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.*

private const val REFETCH_DEBOUNCE_MS = 500L

private data class BooksKey(
    val userId: UserId?,
    val library: Library,
    val query: LibraryQuery,
    val showsSeries: Boolean,
    val series: String?,
)

private class BookTitles(
    val books: LibraryTitles<Book>?,
    val series: LibraryTitles<BookSeries>?,
) {
    val shown: LibraryTitles<*> get() = checkNotNull(books ?: series)
}

/** Returning from a book continues at the same place. */
private var lastTitles: Pair<BooksKey, BookTitles>? = null

@Composable
internal fun BookLibraryScreen(library: Library) {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    val address = rememberLibraryAddress(library.id, SERIES)
    val query = remember(address) { parseLibraryQuery(address).run { LibraryQuery(sort, descending, genre, decade) } }
    val showsSeries = showsSeries(address)
    val series = seriesName(address)
    val titlesKey = BooksKey(client.user.authedUser()?.id, library, query, showsSeries, series)
    val titles = remember(titlesKey) {
        lastTitles?.takeIf { it.first == titlesKey }?.second ?: BookTitles(
            books = LibraryTitles { offset, limit ->
                client.books.getBooks(library.id, offset, limit, query, series).run { LibraryPage(books, offset, total) }
            }.takeIf { !showsSeries },
            series = LibraryTitles { offset, limit ->
                client.books
                    .getSeries(library.id, offset, limit, query.descending == true)
                    .run { LibraryPage(this.series, offset, total) }
            }.takeIf { showsSeries },
        ).also { lastTitles = titlesKey to it }
    }
    val shown = titles.shown
    val scope = rememberCoroutineScope()
    val refresh: () -> Unit = { scope.launch { shown.refresh() } }
    LaunchedEffect(titles) {
        launch { shown.refresh() }
        merge(
            client.notifications.notifications.filter {
                (it is Notification.MediaChanged && it.libraryId == library.id) || it is Notification.SessionReady
            },
            client.books.revision.drop(1),
        ).debounce(REFETCH_DEBOUNCE_MS).collect { shown.refresh() }
    }
    val filters by produceState(LibraryFilters(), library.id) {
        value = runCatching { client.library.getLibraryFilters(library.id) }.getOrDefault(value)
    }
    val libraryUrl = "/library/${library.id}"

    fun setQuery(newQuery: LibraryQuery) {
        client.keepSelection(library.id, LibrarySelection(newQuery))
        router.navigate(libraryUrl + newQuery.toAddressQuery(), replace = true)
    }

    val total = shown.total
    if (total == 0 && !query.isFiltered && !showsSeries && series == null) return LibraryEmpty(library)
    Div({ classes("as-library") }) {
        Div({ classes("as-library-header") }) {
            Div({ classes("as-library-title-row") }) {
                H1 { Text(series ?: library.name) }
                Span({
                    classes("as-library-count")
                    attr("role", "status")
                }) { Text(total?.let { if (showsSeries) "$it series" else bookCountLabel(it) }.orEmpty()) }
            }
            if (series != null) {
                CardLink("$libraryUrl?view=$SERIES", { classes("as-media-muted") }) { Text("All series in ${library.name}") }
            } else {
                Div({
                    classes("as-library-views")
                    attr("role", "group")
                    attr("aria-label", "Show")
                }) {
                    ViewButton("Books", isSelected = !showsSeries) { setQuery(LibraryQuery()) }
                    ViewButton("Series", isSelected = showsSeries) {
                        client.keepSelection(library.id, LibrarySelection(showsGroups = true))
                        router.navigate("$libraryUrl?view=$SERIES", replace = true)
                    }
                }
                if (!showsSeries) LibraryControls(MediaKind.BOOK, query, filters, ::setQuery)
            }
        }
        val menu = rememberContextMenuState()
        when {
            total == null && shown.hasFailed -> LoadFailed("Couldn't load this library.", refresh)

            total == 0 && query.isFiltered -> NoMatches { setQuery(query.withoutFilters()) }

            total == 0 -> P({ classes("as-library-none") }) { Text(if (showsSeries) "There are no series." else "There are no books.") }

            else -> key(titles) {
                WithLetters(library.id, query.takeIf { !showsSeries && series == null }, shown) {
                    titles.books?.let { books -> CardGrid(books, menu) { BookCard(it, menu) } }
                    titles.series?.let { list -> CardGrid(list, menu) { SeriesCard(it, library.id, menu) } }
                }
            }
        }
        if (total != null && shown.hasFailed) LoadFailed("Some titles couldn't be loaded.", refresh)
    }
}

@Composable
internal fun BookCard(
    book: Book,
    menu: ContextMenuState,
    isCurrent: Boolean = false,
) {
    PosterCard(
        title = book.title,
        url = "/book/${book.id}",
        images = listOfNotNull(book.coverId?.let(::CardImage)),
        menu = menu,
        subtitle = book.author ?: "\u00A0",
        detail = book.seriesLabel,
        state = book.mediaState,
        status = book.progressLabel,
        icon = "bi-book",
        isCurrent = isCurrent,
    )
}

@Composable
private fun SeriesCard(
    series: BookSeries,
    libraryId: LibraryId,
    menu: ContextMenuState,
) {
    PosterCard(
        title = series.name,
        url = seriesUrl(libraryId, series.name),
        images = listOfNotNull(series.coverId?.let(::CardImage)),
        menu = menu,
        subtitle = series.author ?: "\u00A0",
        detail = bookCountLabel(series.bookCount),
        icon = "bi-book",
    )
}
