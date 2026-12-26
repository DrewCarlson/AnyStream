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
import anystream.components.ContextMenuState
import anystream.components.EmptyState
import anystream.components.ErrorBar
import anystream.components.ErrorState
import anystream.components.LibraryControls
import anystream.components.PageHeader
import anystream.components.PosterCard
import anystream.components.SelectableCard
import anystream.components.SelectionBar
import anystream.components.WithLetters
import anystream.components.cardMenu
import anystream.components.menuItem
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
import anystream.presentation.core.latest
import anystream.state.LibraryPage
import anystream.state.LibraryTitles
import anystream.state.Selection
import anystream.state.WatchStates
import anystream.state.WatchWording
import anystream.state.bookStates
import anystream.state.keepSelection
import anystream.state.rememberLibraryAddress
import anystream.state.rememberWatchStates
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
import org.jetbrains.compose.web.dom.Div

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
    val query = remember(address) { parseLibraryQuery(address) }
    val showsSeries = showsSeries(address)
    val series = seriesName(address)
    val titlesKey = BooksKey(client.user.authedUser()?.id, library, query, showsSeries, series)
    val titles = remember(titlesKey) {
        lastTitles?.takeIf { it.first == titlesKey }?.second ?: BookTitles(
            books = LibraryTitles { offset, limit ->
                client.books
                    .getBooks(library.id, offset, limit, query, series)
                    .run { LibraryPage(books, offset, total, books.bookStates()) }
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
    val states = rememberWatchStates(shown.userStates, load = shown to shown.loads, onChanged = refresh, wording = WatchWording.BOOKS)
    val selection = remember(titles) { Selection() }
    LaunchedEffect(titles) {
        launch { shown.refresh() }
        merge(
            client.notifications.notifications.filter {
                (it is Notification.MediaChanged && it.libraryId == library.id) || it is Notification.SessionReady
            },
            client.books.revision.drop(1),
        ).debounce(REFETCH_DEBOUNCE_MS).collect { shown.refresh() }
    }
    val filters = client.library.filters(library.id).latest() ?: LibraryFilters()
    val libraryUrl = "/library/${library.id}"

    fun setQuery(newQuery: LibraryQuery) {
        client.keepSelection(library.id, LibrarySelection(newQuery))
        router.navigate(libraryUrl + newQuery.toAddressQuery(), replace = true)
    }

    val total = shown.total
    if (total == 0 && !query.isFiltered && !showsSeries && series == null) return LibraryEmpty(library)
    Div({ classes("as-library") }) {
        PageHeader(
            title = series ?: library.name,
            count = total?.let { if (showsSeries) "$it series" else bookCountLabel(it) }.orEmpty(),
            hasBackButton = series != null,
        ) {
            ViewSwitch(listOf(false to "Books", true to "Series"), showsSeries || series != null) { isSeries ->
                if (isSeries) {
                    client.keepSelection(library.id, LibrarySelection(showsGroups = true))
                    router.navigate("$libraryUrl?view=$SERIES", replace = true)
                } else {
                    setQuery(LibraryQuery())
                }
            }
        }
        if (series == null && !showsSeries) {
            Div({ classes("as-library-header") }) { LibraryControls(MediaKind.BOOK, query, filters, ::setQuery) }
        }
        val menu = rememberContextMenuState()
        when {
            total == null && shown.hasFailed -> ErrorState("Couldn't load this library", onRetry = refresh)

            total == 0 && query.isFiltered -> NoMatches { setQuery(query.withoutFilters()) }

            total == 0 && showsSeries -> EmptyState("bi-collection", "No series yet", "Books that belong to a series appear here.")

            total == 0 -> EmptyState("bi-book", "No books in this series")

            else -> key(titles) {
                WithLetters(library.id, query.takeIf { !showsSeries && series == null }, shown) {
                    titles.books?.let { books ->
                        CardGrid(books, menu) { book ->
                            SelectableCard(book.id, book.title, selection, order = { books.loaded.map(Book::id) }) {
                                BookCard(book, menu, states, selection = selection)
                            }
                        }
                    }
                    titles.series?.let { list -> CardGrid(list, menu) { SeriesCard(it, library.id, menu) } }
                }
            }
        }
        if (total != null && shown.hasFailed) ErrorBar("Some titles couldn't be loaded.", refresh)
        titles.books?.let { books -> if (total != null) SelectionBar(selection, books.loaded.map(Book::id), total, states) }
        menu.Render()
    }
}

@Composable
internal fun BookCard(
    book: Book,
    menu: ContextMenuState,
    /** Null where nothing can be changed. */
    states: WatchStates? = null,
    isCurrent: Boolean = false,
    selection: Selection? = null,
) {
    val isChanged = states?.isChanged(book.id) == true
    val state = if (isChanged) states[book.id] else book.mediaState
    PosterCard(
        title = book.title,
        url = "/book/${book.id}",
        images = listOfNotNull(book.coverId?.let(::CardImage)),
        menu = menu,
        subtitle = book.author ?: book.seriesLabel ?: "\u00A0",
        detail = book.seriesLabel.takeIf { book.author != null },
        state = state,
        status = if (isChanged) "Finished".takeIf { state?.isWatched == true } else book.progressLabel,
        icon = "bi-book",
        isCurrent = isCurrent,
        menuItems = states?.cardMenu(book.id, book.title, wording = WatchWording.BOOKS).orEmpty() +
            listOfNotNull(selection?.menuItem(book.id)),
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
        subtitle = series.author ?: bookCountLabel(series.bookCount),
        detail = bookCountLabel(series.bookCount).takeIf { series.author != null },
        icon = "bi-book",
    )
}
