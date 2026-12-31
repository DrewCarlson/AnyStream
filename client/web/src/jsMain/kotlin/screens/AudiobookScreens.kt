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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import anystream.LocalAnyStreamClient
import anystream.components.ActiveFilters
import anystream.components.CardImage
import anystream.components.CardLink
import anystream.components.ContextMenuItem
import anystream.components.ContextMenuState
import anystream.components.EmptyState
import anystream.components.ErrorState
import anystream.components.LibraryToolbar
import anystream.components.LocalToaster
import anystream.components.MediaShelf
import anystream.components.PageHeader
import anystream.components.PosterCard
import anystream.components.PosterGridSkeleton
import anystream.components.SelectableCard
import anystream.components.SelectionBar
import anystream.components.ToastLevel
import anystream.components.activity.BiIcon
import anystream.components.cardMenu
import anystream.components.media.MediaBackButton
import anystream.components.media.TitleOptionButtons
import anystream.components.media.TitleOptionDialogs
import anystream.components.media.TitleRatings
import anystream.components.menuItem
import anystream.components.rememberContextMenuState
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.api.Audiobook
import anystream.models.api.AudiobookResponse
import anystream.models.api.AudiobooksResponse
import anystream.music.Cover
import anystream.music.LocalMusicPlayer
import anystream.music.RowNumber
import anystream.presentation.audiobook.AudiobookGroup
import anystream.presentation.audiobook.AudiobookGroupKey
import anystream.presentation.audiobook.AudiobookLibraryScreenPresenter
import anystream.presentation.audiobook.AudiobookLibraryScreenProps
import anystream.presentation.audiobook.AudiobookScreenModel
import anystream.presentation.audiobook.AudiobookSelection
import anystream.presentation.audiobook.AudiobookSessions
import anystream.presentation.audiobook.AudiobookView
import anystream.presentation.audiobook.ReloadAfterPlaying
import anystream.presentation.audiobook.authorNames
import anystream.presentation.audiobook.bookCountLabel
import anystream.presentation.audiobook.byAuthor
import anystream.presentation.audiobook.bySeries
import anystream.presentation.audiobook.chapterTitle
import anystream.presentation.audiobook.facts
import anystream.presentation.audiobook.filters
import anystream.presentation.audiobook.find
import anystream.presentation.audiobook.matching
import anystream.presentation.audiobook.mediaState
import anystream.presentation.audiobook.playedShare
import anystream.presentation.audiobook.progressLabel
import anystream.presentation.audiobook.seriesLabel
import anystream.presentation.audiobook.summary
import anystream.presentation.core.LastLoaded
import anystream.presentation.manage.ManagedTitle
import anystream.presentation.music.MusicState
import anystream.routing.Routes
import anystream.state.Selection
import anystream.state.WatchStates
import anystream.state.WatchWording
import anystream.state.audiobookStates
import anystream.state.rememberWatchStates
import anystream.util.audiobookAddress
import anystream.util.authorUrl
import anystream.util.formatted
import anystream.util.isFiltered
import anystream.util.parseAudiobookGroup
import anystream.util.parseAudiobookSelection
import anystream.util.withoutFilters
import app.softwork.routingcompose.Router
import org.jetbrains.compose.web.dom.*
import kotlin.time.Duration

/** Returning from a book continues with what was loaded. */
private var lastLibrary: Pair<LibraryId, LastLoaded>? = null

@Composable
internal fun AudiobookLibraryScreen(library: Library) {
    val client = LocalAnyStreamClient.current
    val address by Router.current.getPath("/")
    val presenter = remember(client) { AudiobookLibraryScreenPresenter(client) }
    val lastLoaded = remember(library.id) {
        lastLibrary?.takeIf { it.first == library.id }?.second ?: LastLoaded().also { lastLibrary = library.id to it }
    }
    // The address has what is listed.
    val sessions = remember { AudiobookSessions() }
    val model = presenter.model(AudiobookLibraryScreenProps(library.id, sessions = sessions, lastLoaded = lastLoaded))
    when (val state = model.state) {
        MusicState.Loading -> {
            LoadingBooks(library)
        }

        MusicState.NotFound -> {
            LibraryEmpty(library)
        }

        is MusicState.LoadingFailed -> {
            ErrorState("Couldn't load this library", onRetry = state.onRetry)
        }

        is MusicState.Loaded -> {
            val books = state.content.books
            if (books.isEmpty()) LibraryEmpty(library) { PodcastsLink() } else Books(library, state.content, address)
        }
    }
}

@Composable
private fun Books(
    library: Library,
    content: AudiobooksResponse,
    address: String,
) {
    val client = LocalAnyStreamClient.current
    val states = rememberWatchStates(
        states = remember(content) { content.books.audiobookStates() },
        load = content,
        onChanged = client.books::onChanged,
        wording = WatchWording.AUDIOBOOKS,
    )
    val group = remember(address) { parseAudiobookGroup(library.id, address) }
    val menu = rememberContextMenuState()
    Div({ classes("as-library") }) {
        if (group == null) {
            AllBooks(library, content, parseAudiobookSelection(address), menu, states)
        } else {
            GroupBooks(group, content.books.find(group), menu, states)
        }
    }
    menu.Render()
}

@Composable
private fun LoadingBooks(library: Library) {
    Div({ classes("as-library") }) {
        PageHeader(library.name)
        Div({
            classes("as-book-grid")
            attr("role", "status")
            attr("aria-label", "Loading")
        }) { PosterGridSkeleton(count = 24, isSquare = true) }
    }
}

@Composable
private fun GroupBooks(
    key: AudiobookGroupKey,
    group: AudiobookGroup?,
    menu: ContextMenuState,
    states: WatchStates,
) {
    val books = group?.books.orEmpty()
    PageHeader(key.name, bookCountLabel(books.size), hasBackButton = true) {
        Views(key.libraryId, AudiobookSelection(if (key.isSeries) AudiobookView.SERIES else AudiobookView.AUTHORS))
    }
    BookGrid(books, menu, states) { it.year?.toString() ?: it.authorNames }
}

@Composable
private fun Views(
    libraryId: LibraryId,
    selection: AudiobookSelection,
) {
    val router = Router.current
    ViewSwitch(AudiobookView.entries.map { it to it.label }, selection.view) { view ->
        router.navigate(audiobookAddress(libraryId, selection.copy(view = view)), replace = true)
    }
}

@Composable
private fun AllBooks(
    library: Library,
    content: AudiobooksResponse,
    selection: AudiobookSelection,
    menu: ContextMenuState,
    states: WatchStates,
) {
    val router = Router.current
    val books = content.books
    val query = selection.query
    val shown = remember(books, query) { books.matching(query) }
    val filters = remember(content) { content.filters() }

    fun setQuery(newQuery: LibraryQuery) {
        router.navigate(audiobookAddress(library.id, selection.copy(query = newQuery)), replace = true)
    }
    val count = bookCountLabel(if (selection.view == AudiobookView.BOOKS) shown.size else books.size)
    PageHeader(library.name, count) {
        PodcastsLink()
        if (selection.view == AudiobookView.BOOKS) {
            LibraryToolbar(MediaKind.AUDIOBOOK, query, filters, ::setQuery, resultLabel = count.takeIf { shown.isNotEmpty() })
        }
        Views(library.id, selection)
    }
    when (selection.view) {
        AudiobookView.BOOKS -> {
            val selected = remember(library.id, query) { Selection() }
            if (query.isFiltered) {
                Div({ classes("as-library-filters") }) { ActiveFilters(MediaKind.AUDIOBOOK, query, filters, ::setQuery) }
            }
            if (shown.isEmpty()) NoMatches { setQuery(query.withoutFilters()) }
            BookGrid(shown, menu, states, selected, Audiobook::authorNames)
            SelectionBar(selected, shown.map(Audiobook::id), shown.size, states)
        }

        AudiobookView.AUTHORS -> {
            GroupGrid(library.id, remember(books) { books.byAuthor() }, isSeries = false, menu)
        }

        AudiobookView.SERIES -> {
            val series = remember(books) { books.bySeries() }
            if (series.isEmpty()) {
                EmptyState("bi-collection", "No series yet", "Books that belong to a series appear here.")
            } else {
                GroupGrid(library.id, series, isSeries = true, menu)
            }
        }
    }
}

@Composable
private fun PodcastsLink() {
    CardLink("/${Routes.Podcasts.path}", {
        classes("as-btn-secondary", "as-toolbar-button", "as-toolbar-start")
        attr("aria-label", "Podcasts")
    }) {
        BiIcon(PODCAST_ICON)
        Span({ classes("as-toolbar-label") }) { Text("Podcasts") }
    }
}

@Composable
private fun Cards(content: @Composable () -> Unit) {
    Div({ classes("as-book-grid") }) { Div({ classes("as-poster-grid") }) { content() } }
}

@Composable
private fun BookGrid(
    books: List<Audiobook>,
    menu: ContextMenuState,
    states: WatchStates,
    selection: Selection? = null,
    subtitle: (Audiobook) -> String,
) {
    Cards {
        books.forEach { book ->
            key(book.id.value) {
                val card = @Composable { AudiobookCard(book, menu, subtitle(book), states, selection) }
                if (selection == null) {
                    card()
                } else {
                    SelectableCard(book.id, book.title, selection, order = { books.map(Audiobook::id) }) { card() }
                }
            }
        }
    }
}

@Composable
private fun GroupGrid(
    libraryId: LibraryId,
    groups: List<AudiobookGroup>,
    isSeries: Boolean,
    menu: ContextMenuState,
) {
    Cards {
        groups.forEach { group ->
            key(group.name) {
                PosterCard(
                    title = group.name,
                    url = if (isSeries) audiobookAddress(AudiobookGroupKey(libraryId, group.name, true)) else authorUrl(group.name),
                    images = listOfNotNull(group.books.firstNotNullOfOrNull(Audiobook::coverId)?.let(::CardImage)),
                    menu = menu,
                    subtitle = bookCountLabel(group.books.size),
                    isSquare = true,
                )
            }
        }
    }
}

@Composable
internal fun AudiobookCard(
    book: Audiobook,
    menu: ContextMenuState,
    subtitle: String = book.authorNames,
    /** Null where nothing can be changed. */
    states: WatchStates? = null,
    selection: Selection? = null,
    isCurrent: Boolean = false,
) {
    val isChanged = states?.isChanged(book.id) == true
    val state = if (isChanged) states[book.id] else book.mediaState
    PosterCard(
        title = book.title,
        url = "/audiobook/${book.id}",
        images = listOfNotNull(book.coverId?.let(::CardImage)),
        menu = menu,
        subtitle = listOfNotNull(subtitle.ifEmpty { null }, book.seriesLabel).joinToString(" · ").ifEmpty { "\u00A0" },
        state = state,
        isSquare = true,
        isCurrent = isCurrent,
        status = if (isChanged) "Finished".takeIf { state?.isWatched == true } else book.progressLabel,
        menuItems = states?.audiobookMenu(book.id, book.title).orEmpty() + listOfNotNull(selection?.menuItem(book.id)),
    )
}

/** Empty for the book in the player, which would store its own position again. */
@Composable
internal fun WatchStates.audiobookMenu(
    id: MetadataId,
    title: String,
): List<ContextMenuItem> {
    val playing = LocalMusicPlayer.current.book?.book
    return if (id == playing?.id) emptyList() else cardMenu(id, title, wording = WatchWording.AUDIOBOOKS)
}

@Composable
internal fun AudiobookScreen(model: AudiobookScreenModel) {
    val toaster = LocalToaster.current
    LaunchedEffect(model.message) {
        val message = model.message ?: return@LaunchedEffect
        toaster.show(message.removeSuffix("."), ToastLevel.Error, "Check your connection and try again.")
        model.onMessageShown()
    }
    MusicPage(model.state, "audiobook") { BookPage(it, model) }
}

@Composable
private fun BookPage(
    content: AudiobookResponse,
    model: AudiobookScreenModel,
) {
    val player = LocalMusicPlayer.current
    val book = content.book
    TitleOptionDialogs(book.title, model.options)
    val client = LocalAnyStreamClient.current
    val menu = rememberContextMenuState()
    val states = rememberWatchStates(
        states = remember(content) { (content.series + content.moreByAuthor).audiobookStates() },
        load = content,
        onChanged = client.books::onChanged,
        wording = WatchWording.AUDIOBOOKS,
    )
    val isInPlayer = player.book?.book?.id == book.id
    ReloadAfterPlaying(isInPlayer, model.onPlayed)
    Section({ classes("as-media-hero") }) {
        MediaBackButton()
        Div({ classes("as-music-header") }) {
            Cover(book.coverId, 600)
            Div {
                H1 { Text(book.title) }
                Div({ classes("as-book-groups") }) {
                    book.authors.forEach { name ->
                        if (model.options.rating == null) {
                            // Those of podcasts have no page.
                            Span({ classes("as-music-artist") }) { Text(name) }
                        } else {
                            CardLink(authorUrl(name), { classes("as-music-artist") }) { Text(name) }
                        }
                    }
                    book.series?.let { SeriesLink(content, book.seriesLabel ?: it, it) }
                }
                if (book.narrators.isNotEmpty()) P { Text("Read by ${book.narrators.joinToString()}") }
                content.summary().ifEmpty { null }?.let { P({ classes("as-media-muted") }) { Text(it) } }
                TitleRatings(book.title, model.options)
                ReadingProgressBar(book.playedShare, book.progressLabel)
                Div({ classes("as-music-actions") }) {
                    if (content.parts.isNotEmpty()) {
                        Button({
                            classes("as-btn-primary")
                            attr("type", "button")
                            onClick { player.continueBook(book.id, onFailure = { player.playBook(content) }) }
                        }) {
                            BiIcon("bi-play-fill")
                            Text(if (book.playedShare == null) "Play" else "Continue")
                        }
                    }
                    val isFinished = book.progress?.isFinished == true
                    if (isFinished) content.nextInSeries?.let { NextInSeries("/audiobook/${it.id}", it.title) }
                    content.ebookId?.let { OtherEditionLink("/book/$it", "Ebook", "bi-book") }
                    // The player would store its own position again.
                    if (!isInPlayer) {
                        val resetLabel = "Mark as not started"
                        FinishedButton(isFinished, "Mark as finished", resetLabel, model.onFinishedChange)
                    }
                    val forget = if (!isInPlayer &&
                        book.playedShare != null
                    ) {
                        resetProgress("Mark as not started") { model.onFinishedChange(false) }
                    } else {
                        null
                    }
                    TitleOptionButtons(
                        ManagedTitle(book.id, MediaType.AUDIOBOOK, book.title, book.authors.joinToString()),
                        model.options,
                        listOf(listOfNotNull(forget)),
                    )
                }
            }
        }
    }
    Div({ classes("as-person-titles") }) {
        content.overview?.ifBlank { null }?.let { P({ classes("as-media-overview", "as-book-description") }) { Text(it) } }
        if (content.chapters.isNotEmpty()) Chapters(content, isInPlayer)
        BookFacts(content.facts())
        AboutAuthors(content.aboutAuthors, content.detailsUrl)
    }
    if (content.series.size > 1) {
        MediaShelf(book.series ?: "Series", content.series, key = { it.id.value }) {
            AudiobookCard(it, menu, states = states, isCurrent = it.id == book.id)
        }
    }
    MediaShelf("More by ${book.authors.firstOrNull().orEmpty()}", content.moreByAuthor, key = { it.id.value }) {
        AudiobookCard(it, menu, states = states)
    }
    menu.Render()
}

@Composable
private fun SeriesLink(
    content: AudiobookResponse,
    label: String,
    name: String,
) {
    val libraryId = content.libraryId
    if (libraryId == null) {
        Span { Text(label) }
    } else {
        CardLink(audiobookAddress(AudiobookGroupKey(libraryId, name, isSeries = true)), { classes("as-music-artist") }) { Text(label) }
    }
}

@Composable
private fun Chapters(
    content: AudiobookResponse,
    isInPlayer: Boolean,
) {
    val player = LocalMusicPlayer.current
    // Only changes with the chapter, unlike the position.
    val playing by remember(content, isInPlayer) {
        derivedStateOf { if (isInPlayer) content.chapterAt(player.shownPosition) else -1 }
    }
    H2({ classes("as-media-section-title") }) { Text("Chapters") }
    Ol({ classes("as-music-tracks") }) {
        content.chapters.forEachIndexed { index, chapter ->
            Li {
                Button({
                    classes("as-music-row")
                    attr("type", "button")
                    attr("aria-label", "Play ${content.chapterTitle(index)}")
                    if (index == playing) attr("aria-current", "true")
                    onClick { player.playBook(content, chapter.start) }
                }) {
                    RowNumber((index + 1).toString())
                    Span({ classes("as-music-names") }) {
                        Span({ classes("as-music-title") }) { Text(content.chapterTitle(index)) }
                    }
                    if (chapter.duration > Duration.ZERO) Span({ classes("as-music-muted") }) { Text(chapter.duration.formatted()) }
                }
            }
        }
    }
}
