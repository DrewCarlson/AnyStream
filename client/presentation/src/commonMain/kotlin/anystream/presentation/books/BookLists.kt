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
package anystream.presentation.books

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import anystream.client.AnyStreamClient
import anystream.client.LibrarySelection
import anystream.client.LibrarySelections
import anystream.models.Library
import anystream.models.LibraryFilters
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.UserId
import anystream.models.api.Book
import anystream.models.api.BookSeries
import anystream.models.api.BooksResponse
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.core.ScreenModel
import anystream.presentation.library.LibraryPage
import anystream.presentation.library.LibraryPages
import anystream.presentation.library.PagedSession
import anystream.presentation.library.Paging
import anystream.presentation.library.loadPages
import anystream.presentation.music.MusicState
import anystream.presentation.music.loadDetails
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/** What of a library is listed. */
data class BookSelection(
    val showsSeries: Boolean = false,
    /** For books. */
    val query: LibraryQuery = LibraryQuery(),
    val isSeriesDescending: Boolean = false,
)

@Stable
class BookLibrarySession(
    selection: BookSelection = BookSelection(),
    onLoaded: (BookSelection) -> Unit = {},
) : PagedSession<BookSelection>(selection, onLoaded)

@Stable
class BookLibrarySessions(
    private val selections: LibrarySelections,
    private val userId: UserId?,
) {
    private val sessions = mutableMapOf<LibraryId, BookLibrarySession>()

    operator fun get(libraryId: LibraryId): BookLibrarySession =
        sessions.getOrPut(libraryId) {
            val selection = selections.find(userId, libraryId).run { BookSelection(showsGroups, query, areGroupsDescending) }
            BookLibrarySession(selection) {
                selections.save(userId, libraryId, LibrarySelection(it.query, it.showsSeries, it.isSeriesDescending))
            }
        }
}

data class BookLibraryScreenProps(
    val library: Library,
    val session: BookLibrarySession,
    val lastLoaded: LastLoaded = LastLoaded(),
)

sealed interface BookLibraryScreenModel : ScreenModel {
    data object Loading : BookLibraryScreenModel

    data class Loaded(
        val library: Library,
        /** What the user chose. */
        val selection: BookSelection = BookSelection(),
        /** What is listed, follows [selection]. */
        val loadedSelection: BookSelection = selection,
        val onSelectionChange: (BookSelection) -> Unit = {},
        val books: List<Book> = emptyList(),
        val series: List<BookSeries> = emptyList(),
        /** Including those that aren't loaded yet. */
        val total: Int = books.size + series.size,
        val filters: LibraryFilters = LibraryFilters(),
        val paging: Paging = Paging.COMPLETE,
        val onLoadMore: () -> Unit = {},
        /** Where each letter starts, empty when there is no use for it. */
        val letters: Map<String, Int>? = emptyMap(),
        /** Loads everything up to the title at this place. */
        val onJumpTo: (offset: Int) -> Unit = {},
        val isRefreshing: Boolean = false,
        val onRefresh: () -> Unit = {},
        /** Something that failed. */
        val message: String? = null,
        val onMessageShown: () -> Unit = {},
        val marks: BookMarks = BookMarks(),
    ) : BookLibraryScreenModel {
        val countLabel: String get() = if (loadedSelection.showsSeries) "$total series" else bookCountLabel(total)
    }

    data class LoadingFailed(
        val onRetry: () -> Unit,
    ) : BookLibraryScreenModel
}

@SingleIn(AppScope::class)
@Inject
class BookLibraryScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<BookLibraryScreenProps, BookLibraryScreenModel> {
    @Composable
    override fun model(props: BookLibraryScreenProps): BookLibraryScreenModel {
        val libraryId = props.library.id
        val revision by client.books.revision.collectAsState()
        val marks = produceBookMarks(client)
        val pages = client.loadPages<BookSelection, Any>(
            libraryId = libraryId,
            session = props.session,
            lastLoaded = props.lastLoaded,
            id = { if (it is Book) it.id else (it as BookSeries).name },
            revision = revision,
            queryOf = { selection -> selection.query.takeIf { !selection.showsSeries } },
        ) { selection, offset, limit ->
            if (selection.showsSeries) {
                client.books.getSeries(libraryId, offset, limit, selection.isSeriesDescending).run { LibraryPage(series, total) }
            } else {
                client.books.getBooks(libraryId, offset, limit, selection.query).run { LibraryPage(books, total) }
            }
        }
        return when (pages) {
            LibraryPages.Loading -> BookLibraryScreenModel.Loading

            is LibraryPages.LoadingFailed -> BookLibraryScreenModel.LoadingFailed(pages.onRetry)

            is LibraryPages.Loaded -> BookLibraryScreenModel.Loaded(
                library = props.library,
                selection = pages.selection,
                loadedSelection = pages.loadedSelection,
                onSelectionChange = { props.session.selection = it },
                books = pages.items.filterIsInstance<Book>(),
                series = pages.items.filterIsInstance<BookSeries>(),
                total = pages.total,
                filters = pages.filters,
                paging = pages.paging,
                onLoadMore = pages.onLoadMore,
                letters = pages.letters,
                onJumpTo = pages.onJumpTo,
                isRefreshing = pages.isRefreshing,
                onRefresh = pages.onRefresh,
                message = pages.message,
                onMessageShown = pages.onMessageShown,
                marks = marks,
            )
        }
    }
}

data class BookSeriesScreenProps(
    val libraryId: LibraryId,
    val name: String,
    val lastLoaded: LastLoaded = LastLoaded(),
)

data class BookSeriesScreenModel(
    val name: String,
    val state: MusicState<BooksResponse>,
    val marks: BookMarks = BookMarks(),
) : ScreenModel

@SingleIn(AppScope::class)
@Inject
class BookSeriesScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<BookSeriesScreenProps, BookSeriesScreenModel> {
    @Composable
    override fun model(props: BookSeriesScreenProps): BookSeriesScreenModel {
        val libraryId = props.libraryId
        val revision by client.books.revision.collectAsState()
        return BookSeriesScreenModel(
            name = props.name,
            state = loadDetails(client, libraryId to props.name, props.lastLoaded, { libraryId }, revision) {
                client.books.getBooks(libraryId, series = props.name)
            },
            marks = produceBookMarks(client),
        )
    }
}
