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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.CardImage
import anystream.components.CardLink
import anystream.components.ContextMenuState
import anystream.components.ControlSelect
import anystream.components.EmptyState
import anystream.components.ErrorState
import anystream.components.LocalToaster
import anystream.components.OverflowMenu
import anystream.components.PageHeader
import anystream.components.PosterCard
import anystream.components.PosterGridSkeleton
import anystream.components.ToastLevel
import anystream.components.activity.BiIcon
import anystream.components.media.ArtworkDialog
import anystream.components.media.ArtworkFormat
import anystream.components.media.MediaBackButton
import anystream.components.media.changeArtwork
import anystream.components.rememberContextMenuState
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.api.Audiobook
import anystream.models.api.AudiobookResponse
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
import anystream.presentation.audiobook.AudiobookSort
import anystream.presentation.audiobook.AudiobookView
import anystream.presentation.audiobook.ReloadAfterPlaying
import anystream.presentation.audiobook.authorNames
import anystream.presentation.audiobook.bookCountLabel
import anystream.presentation.audiobook.byAuthor
import anystream.presentation.audiobook.bySeries
import anystream.presentation.audiobook.chapterTitle
import anystream.presentation.audiobook.find
import anystream.presentation.audiobook.mediaState
import anystream.presentation.audiobook.playedShare
import anystream.presentation.audiobook.progressLabel
import anystream.presentation.audiobook.seriesLabel
import anystream.presentation.audiobook.sortedBooks
import anystream.presentation.audiobook.summary
import anystream.presentation.core.LastLoaded
import anystream.presentation.music.MusicState
import anystream.routing.Routes
import anystream.util.audiobookAddress
import anystream.util.formatted
import anystream.util.parseAudiobookGroup
import anystream.util.parseAudiobookSelection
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
            if (books.isEmpty()) LibraryEmpty(library) { PodcastsLink() } else Books(library, books, address)
        }
    }
}

@Composable
private fun Books(
    library: Library,
    books: List<Audiobook>,
    address: String,
) {
    val group = remember(address) { parseAudiobookGroup(library.id, address) }
    val menu = rememberContextMenuState()
    Div({ classes("as-library") }) {
        if (group == null) AllBooks(library, books, parseAudiobookSelection(address), menu) else GroupBooks(group, books.find(group), menu)
    }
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
) {
    val books = group?.books.orEmpty()
    PageHeader(key.name, bookCountLabel(books.size), hasBackButton = true) {
        Views(key.libraryId, AudiobookSelection(if (key.isSeries) AudiobookView.SERIES else AudiobookView.AUTHORS))
    }
    BookGrid(books, menu) { it.year?.toString() ?: it.authorNames }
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
    books: List<Audiobook>,
    selection: AudiobookSelection,
    menu: ContextMenuState,
) {
    val router = Router.current
    PageHeader(library.name, bookCountLabel(books.size)) {
        PodcastsLink()
        if (selection.view == AudiobookView.BOOKS) {
            ControlSelect("Sort by", AudiobookSort.entries.map { it to it.label }, selection.sort) {
                router.navigate(audiobookAddress(library.id, selection.copy(sort = it)), replace = true)
            }
        }
        Views(library.id, selection)
    }
    when (selection.view) {
        AudiobookView.BOOKS -> {
            BookGrid(remember(books, selection.sort) { books.sortedBooks(selection.sort) }, menu, Audiobook::authorNames)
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
    subtitle: (Audiobook) -> String,
) {
    Cards { books.forEach { key(it.id.value) { AudiobookCard(it, menu, subtitle(it)) } } }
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
                    url = audiobookAddress(AudiobookGroupKey(libraryId, group.name, isSeries)),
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
) {
    PosterCard(
        title = book.title,
        url = "/audiobook/${book.id}",
        images = listOfNotNull(book.coverId?.let(::CardImage)),
        menu = menu,
        subtitle = listOfNotNull(subtitle.ifEmpty { null }, book.seriesLabel).joinToString(" · ").ifEmpty { "\u00A0" },
        state = book.mediaState,
        isSquare = true,
    )
}

@Composable
internal fun AudiobookScreen(model: AudiobookScreenModel) {
    val toaster = LocalToaster.current
    LaunchedEffect(model.message) {
        val message = model.message ?: return@LaunchedEffect
        toaster.show(message.removeSuffix("."), ToastLevel.Error, "Check your connection and try again.")
        model.onMessageShown()
    }
    MusicPage(model.state, "audiobook") { BookPage(it, model.onFinishedChange, model.onPlayed) }
}

@Composable
private fun BookPage(
    content: AudiobookResponse,
    onFinishedChange: (Boolean) -> Unit,
    onPlayed: () -> Unit,
) {
    val player = LocalMusicPlayer.current
    val book = content.book
    val isInPlayer = player.book?.book?.id == book.id
    ReloadAfterPlaying(isInPlayer, onPlayed)
    var isChangingArtwork by remember { mutableStateOf(false) }
    if (isChangingArtwork) ArtworkDialog(book.id, onClose = { isChangingArtwork = false }, format = ArtworkFormat.SQUARE_COVER)
    Section({ classes("as-media-hero") }) {
        MediaBackButton()
        Div({ classes("as-music-header") }) {
            Cover(book.coverId, 600)
            Div {
                H1 { Text(book.title) }
                Div({ classes("as-book-groups") }) {
                    book.authors.forEach { GroupLink(content, it, it, isSeries = false) }
                    book.series?.let { GroupLink(content, book.seriesLabel ?: it, it, isSeries = true) }
                }
                if (book.narrators.isNotEmpty()) P { Text("Read by ${book.narrators.joinToString()}") }
                P({ classes("as-media-muted") }) { Text(content.summary()) }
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
                    // The player would store its own position again.
                    if (!isInPlayer) {
                        val resetLabel = "Mark as not started"
                        FinishedButton(book.progress?.isFinished == true, "Mark as finished", resetLabel, onFinishedChange)
                    }
                    val forget = if (!isInPlayer &&
                        book.playedShare != null
                    ) {
                        resetProgress("Mark as not started") { onFinishedChange(false) }
                    } else {
                        null
                    }
                    val managing = listOfNotNull(changeArtwork { isChangingArtwork = true }, refreshBookDetails(book.id, book.title))
                    OverflowMenu(listOf(listOfNotNull(forget), managing))
                }
            }
        }
    }
    Div({ classes("as-person-titles") }) {
        content.overview?.ifBlank { null }?.let { P({ classes("as-media-overview", "as-book-description") }) { Text(it) } }
        if (content.chapters.isNotEmpty()) Chapters(content, isInPlayer)
        AboutAuthors(content.aboutAuthors, content.detailsUrl)
    }
}

@Composable
private fun GroupLink(
    content: AudiobookResponse,
    label: String,
    name: String,
    isSeries: Boolean,
) {
    val libraryId = content.libraryId
    if (libraryId == null) {
        Span { Text(label) }
    } else {
        CardLink(audiobookAddress(AudiobookGroupKey(libraryId, name, isSeries)), { classes("as-music-artist") }) { Text(label) }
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
