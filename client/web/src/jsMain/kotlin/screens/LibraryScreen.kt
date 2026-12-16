/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
import anystream.components.*
import anystream.components.activity.BiIcon
import anystream.models.*
import anystream.models.api.CollectionBody
import anystream.models.api.CollectionFilter
import anystream.models.api.Notification
import anystream.playerMediaLinkId
import anystream.routing.Routes
import anystream.state.LibraryTitles
import anystream.state.PlaybackEndEffect
import anystream.state.Selection
import anystream.state.WatchStates
import anystream.state.getPage
import anystream.state.keepSelection
import anystream.state.rememberLibraryAddress
import anystream.state.rememberWatchStates
import anystream.util.isFiltered
import anystream.util.parseLibraryQuery
import anystream.util.toAddressQuery
import anystream.util.withoutFilters
import app.softwork.routingcompose.Router
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*

private const val REFETCH_DEBOUNCE_MS = 500L

private data class TitlesKey(
    val userId: UserId?,
    val libraryId: LibraryId,
    val query: LibraryQuery,
)

/** Returning from a title continues at the same place. */
private var lastTitles: Pair<TitlesKey, LibraryTitles<MediaItem>>? = null

@Composable
fun LibraryScreen(libraryId: LibraryId) {
    val client = LocalAnyStreamClient.current
    val libraries by client.library.libraries.collectAsState()
    val library = libraries.firstOrNull { it.id == libraryId }
    if (library == null) {
        key(libraryId) { FindLibrary(libraryId) }
        return
    }
    if (library.mediaKind == MediaKind.MUSIC) {
        key(libraryId) { MusicLibraryScreen(library) }
        return
    }
    if (library.mediaKind == MediaKind.AUDIOBOOK) {
        key(libraryId) { AudiobookLibraryScreen(library) }
        return
    }
    if (library.mediaKind == MediaKind.BOOK) {
        key(libraryId) { BookLibraryScreen(library) }
        return
    }
    val address = rememberLibraryAddress(libraryId)
    val query = remember(address) { parseLibraryQuery(address) }
    val titlesKey = TitlesKey(client.user.authedUser()?.id, libraryId, query)
    val titles = remember(titlesKey) {
        lastTitles?.takeIf { it.first == titlesKey }?.second
            ?: LibraryTitles { offset, limit -> client.library.getPage(library, query, offset, limit) }
                .also { lastTitles = titlesKey to it }
    }
    key(libraryId) { LibraryContent(library, query, titles) }
}

/** The known list may be out of date, so ask the server before giving up. */
@Composable
private fun FindLibrary(libraryId: LibraryId) {
    val client = LocalAnyStreamClient.current
    var attempt by remember { mutableStateOf(0) }
    val isMissing by produceState<Result<Boolean>?>(null, attempt) {
        value = null
        value = try {
            Result.success(client.library.getLibraries().none { it.id == libraryId })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }
    when {
        isMissing?.isFailure == true -> LoadFailed("Couldn't load this library.") { attempt++ }
        isMissing?.getOrNull() == true -> LibraryNotFound()
        else -> FullSizeCenteredLoader()
    }
}

@Composable
private fun LibraryNotFound() {
    val router = Router.current
    EmptyState(
        kind = EmptyStateKind.LIBRARY,
        title = "This library doesn't exist.",
        body = "It may have been removed from the server.",
        primary = EmptyAction("Go to home", onClick = { router.navigate("/home") }),
    )
}

@Composable
internal fun LoadFailed(
    message: String,
    onRetry: () -> Unit,
) {
    Div({
        classes("as-media-empty", "text-center")
        attr("role", "alert")
    }) {
        P { Text(message) }
        Button({
            classes("as-btn-secondary")
            onClick { onRetry() }
        }) { Text("Try again") }
    }
}

@Composable
private fun LibraryContent(
    library: Library,
    query: LibraryQuery,
    titles: LibraryTitles<MediaItem>,
) {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    val scope = rememberCoroutineScope()
    val refresh: () -> Unit = { scope.launch { titles.refresh() } }
    val states = rememberWatchStates(titles.userStates, load = titles to titles.loads, onChanged = refresh)
    val selection = remember(titles) { Selection() }
    PlaybackEndEffect(refresh)
    LaunchedEffect(titles) {
        launch { titles.refresh() }
        client.notifications.notifications
            .filter { (it is Notification.MediaChanged && it.libraryId == library.id) || it is Notification.SessionReady }
            .debounce(REFETCH_DEBOUNCE_MS)
            .collect { titles.refresh() }
    }
    // Older servers have no filters and ignore the order.
    val filters by produceState<LibraryFilters?>(null, library.id) {
        value = runCatching { client.library.getLibraryFilters(library.id) }.getOrNull()
    }
    val total = titles.total

    fun setQuery(newQuery: LibraryQuery) {
        client.keepSelection(library.id, LibrarySelection(newQuery))
        router.navigate("/library/${library.id}${newQuery.toAddressQuery()}", replace = true)
    }

    if (total == 0 && !query.isFiltered) {
        LibraryEmpty(library)
        return
    }
    Div({ classes("as-library") }) {
        LibraryHeader(library, total, query, filters, ::setQuery)
        when {
            total == null && titles.hasFailed -> LoadFailed("Couldn't load this library.", refresh)
            total == 0 -> NoMatches { setQuery(query.withoutFilters()) }
            else -> key(titles) { WithLetters(library.id, query, titles) { TitleGrid(titles, states, selection) } }
        }
        if (total != null && titles.hasFailed) {
            Div({
                classes("as-library-failure")
                attr("role", "alert")
            }) {
                Text("Some titles couldn't be loaded.")
                Button({
                    classes("as-btn-ghost")
                    onClick { refresh() }
                }) { Text("Try again") }
            }
        }
        if (total != null) SelectionBar(selection, titles.loaded.map(MediaItem::mediaId), total, states)
    }
}

@Composable
internal fun NoMatches(onClear: () -> Unit) {
    Div({
        classes("as-media-empty", "text-center")
        attr("role", "status")
    }) {
        P { Text("Nothing in this library matches the filters.") }
        Button({
            classes("as-btn-secondary")
            onClick { onClear() }
        }) { Text("Clear filters") }
    }
}

@Composable
private fun TitleGrid(
    titles: LibraryTitles<MediaItem>,
    states: WatchStates,
    selection: Selection,
) {
    val menu = rememberContextMenuState()
    CardGrid(titles, menu) { item ->
        SelectableCard(item.mediaId, item.contentTitle, selection, order = { titles.loaded.map(MediaItem::mediaId) }) {
            PosterCard(
                title = item.contentTitle,
                url = "/media/${item.mediaId}",
                images = listOf(CardImage(item.mediaId)),
                menu = menu,
                subtitle = item.releaseYear ?: "\u00A0",
                state = states[item.mediaId],
                onPlay = item.playableMediaLink
                    ?.takeIf { item.mediaType == MediaType.MOVIE }
                    ?.let { { playerMediaLinkId.value = it.id } },
                menuItems = states.cardMenu(item.mediaId, item.contentTitle) + selection.menuItem(item.mediaId),
            )
        }
    }
    menu.Render()
}

/** Only the cards around the visible part exist. */
@Composable
internal fun <T> CardGrid(
    titles: LibraryTitles<T>,
    menu: ContextMenuState,
    isSquare: Boolean = false,
    header: (@Composable () -> Unit)? = null,
    card: @Composable (T) -> Unit,
) {
    val total = titles.total
    if (total == null) {
        Div({
            classes("as-library-loading")
            attr("role", "status")
            attr("aria-label", "Loading")
        }) { repeat(40) { PosterCardSkeleton(isSquare = isSquare) } }
        return
    }
    val scope = rememberCoroutineScope()
    var rendered by remember { mutableStateOf<IntRange?>(null) }
    LaunchedEffect(rendered) {
        val range = rendered ?: return@LaunchedEffect
        // Skip what is only passed while scrolling quickly.
        delay(80)
        scope.launch { titles.show(range) }
    }
    VerticalGridScroller(
        items = remember(total) { List(total) { it } },
        bufferPages = 2,
        attrs = { classes("as-library-grid") },
        placeholderBody = { PosterCardSkeleton(isSquare = isSquare) },
        initialScrollTop = remember { titles.scrollTop },
        onScrolled = {
            titles.scrollTop = it
            menu.close()
        },
        onRendered = { rendered = it },
        jumpTarget = titles.jumpTarget,
        onJumped = { titles.jumpTarget = null },
        header = header,
    ) { index ->
        val item = titles[index]
        if (item == null) PosterCardSkeleton(isSquare = isSquare) else card(item)
    }
}

@Composable
private fun LibraryHeader(
    library: Library,
    total: Int?,
    query: LibraryQuery,
    filters: LibraryFilters?,
    onQueryChange: (LibraryQuery) -> Unit,
) {
    val randomPlayer = rememberWebRandomPlayer()
    Div({ classes("as-library-header") }) {
        Div({ classes("as-library-title-row") }) {
            H1 { Text(library.name) }
            Span({
                classes("as-library-count")
                attr("role", "status")
            }) { Text(total?.let { library.mediaKind.countLabel(it) }.orEmpty()) }
            if (filters?.hasCollections == true) {
                LinkedText("/${Routes.Collections(library.id).path}", attrs = { classes("as-library-link") }) {
                    BiIcon("bi-collection-play")
                    Text(" Collections")
                }
                if (query.isFiltered) SaveAsCollection(library.id, query)
            }
            // Older servers have neither filters nor this.
            if (filters != null) PlaySomethingButton { randomPlayer.play(library.id, query) }
            LibraryPinMenu(library)
        }
        if (filters != null || query != LibraryQuery()) {
            LibraryControls(library.mediaKind, query, filters ?: LibraryFilters(), onQueryChange)
        }
    }
}

/** Keeps the filters as a smart collection. */
@Composable
private fun SaveAsCollection(
    libraryId: LibraryId,
    query: LibraryQuery,
) {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val permissions by client.user.permissions.collectAsState(client.user.userPermissions())
    var isOpen by remember { mutableStateOf(false) }
    if (!Permission.check(Permission.ManageCollection, permissions.orEmpty())) return
    Button({
        classes("as-library-link")
        attr("type", "button")
        onClick { isOpen = true }
    }) {
        BiIcon("bi-plus-lg")
        Text(" Save as collection")
    }
    if (!isOpen) return
    PlaylistNameDialog(
        title = "Save as collection",
        confirmLabel = "Save",
        onConfirm = { name ->
            scope.launch {
                try {
                    val collection = client.collections.create(CollectionBody(name, filter = CollectionFilter(libraryId, query)))
                    val action = ToastAction("Open", "/${Routes.Collection(collection.id).path}")
                    toaster.show("$name was added to the collections", ToastLevel.Success, action = action)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    toaster.show("Couldn't create $name", ToastLevel.Error, "Check your connection and try again.")
                }
            }
        },
        onClose = { isOpen = false },
    )
}

private fun MediaKind.countLabel(count: Int): String {
    val noun = when (this) {
        MediaKind.MOVIE -> if (count == 1) "movie" else "movies"
        MediaKind.TV -> if (count == 1) "show" else "shows"
        else -> if (count == 1) "title" else "titles"
    }
    return "${count.asDynamic().toLocaleString()} $noun"
}

private data class LibraryEmptyConfig(
    val kind: EmptyStateKind,
    val headerSubtitle: String,
    val title: String,
    val body: String,
    val primaryLabel: String,
    val features: List<String>,
)

private fun configFor(mediaKind: MediaKind): LibraryEmptyConfig =
    when (mediaKind) {
        MediaKind.MOVIE -> LibraryEmptyConfig(
            kind = EmptyStateKind.MOVIES,
            headerSubtitle = "0 titles",
            title = "No movies in your library yet.",
            body = "Add a folder that contains movie files and AnyStream will automatically " +
                "identify them, fetch posters, and metadata, and make them streamable " +
                "everywhere.",
            primaryLabel = "Add movies library",
            features = listOf(
                "MP4, MKV, MOV, WebM",
                "HDR10, Dolby Vision",
                "Hardware transcoding",
            ),
        )

        MediaKind.TV -> LibraryEmptyConfig(
            kind = EmptyStateKind.SERIES,
            headerSubtitle = "0 shows",
            title = "No shows tracked yet.",
            body = "Add a folder of TV episodes (any standard naming like Show.S01E02 works) and " +
                "AnyStream will organize them into seasons, track new episodes, and keep you " +
                "watching across devices.",
            primaryLabel = "Add TV library",
            features = listOf(
                "Automatic season grouping",
                "New episode tracking",
                "Up-next & continue watching",
            ),
        )

        MediaKind.MUSIC -> LibraryEmptyConfig(
            kind = EmptyStateKind.MUSIC,
            headerSubtitle = "0 albums",
            title = "No music in your library yet.",
            body = "Point AnyStream at a folder of audio files and we'll organize it by artist and " +
                "album, with the covers and tags of your files, and stream your collection to any " +
                "device.",
            primaryLabel = "Add music library",
            features = listOf(
                "FLAC, MP3, Opus, AAC",
                "Artist & album grouping",
                "Shuffle & repeat",
            ),
        )

        MediaKind.AUDIOBOOK -> LibraryEmptyConfig(
            kind = EmptyStateKind.MUSIC,
            headerSubtitle = "0 books",
            title = "No audiobooks in your library yet.",
            body = "Add a folder with one file or one folder per book, such as Author/Series/Title. " +
                "AnyStream reads chapters, narrators and covers from your files, and remembers where " +
                "you stopped on any device.",
            primaryLabel = "Add audiobook library",
            features = listOf(
                "M4B and MP3",
                "Authors & series",
                "Chapters & speed",
            ),
        )

        MediaKind.BOOK -> LibraryEmptyConfig(
            kind = EmptyStateKind.BOOKS,
            headerSubtitle = "0 books",
            title = "No books in your library yet.",
            body = "Point AnyStream at a folder of books and comics and we'll organize them by author and " +
                "series, with the covers and details of your files, and remember where everybody stopped " +
                "reading.",
            primaryLabel = "Add books library",
            features = listOf(
                "EPUB, PDF, CBZ",
                "Series & reading order",
                "Continue on any device",
            ),
        )

        else -> LibraryEmptyConfig(
            kind = EmptyStateKind.LIBRARY,
            headerSubtitle = "0 items",
            title = "This library is empty.",
            body = "Add a folder of ${mediaKind.libraryName.lowercase()} and AnyStream will scan it " +
                "and make everything available here.",
            primaryLabel = "Add a folder",
            features = emptyList(),
        )
    }

@Composable
internal fun LibraryEmpty(library: Library) {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    val permissions by remember {
        client.user.permissions
    }.collectAsState(client.user.userPermissions())
    val canConfigure = Permission.check(Permission.ConfigureSystem, permissions.orEmpty())
    val config = remember(library.mediaKind) { configFor(library.mediaKind) }

    Div({
        classes("overflow-auto")
        style {
            paddingTop(16.px)
            paddingBottom(60.px)
            paddingLeft(32.px)
            paddingRight(32.px)
        }
    }) {
        Div({
            classes("d-flex", "align-items-baseline", "justify-content-between")
            style { marginBottom(28.px) }
        }) {
            Div {
                H1({
                    style {
                        margin(0.px)
                        fontSize(44.px)
                        letterSpacing((-1.1).px)
                        fontWeight(700)
                    }
                }) { Text(library.name) }
                Div({
                    style {
                        opacity(0.55)
                        fontSize(13.px)
                        marginTop(4.px)
                    }
                }) { Text(config.headerSubtitle) }
            }
        }

        EmptyState(
            kind = config.kind,
            title = config.title,
            body = if (canConfigure) {
                config.body
            } else {
                "Ask your server administrator to add a ${library.mediaKind.libraryName.lowercase()} " +
                    "library. New items will appear here automatically."
            },
            primary = if (canConfigure) {
                EmptyAction(
                    label = config.primaryLabel,
                    icon = "bi-plus-lg",
                    onClick = { router.navigate("/settings/library") },
                )
            } else {
                null
            },
        ) {
            if (config.features.isNotEmpty()) {
                EmptyFeatureRow(config.features)
            }
        }
    }
}
