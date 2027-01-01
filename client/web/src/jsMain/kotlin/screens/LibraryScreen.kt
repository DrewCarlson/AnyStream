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
import anystream.presentation.core.latest
import anystream.presentation.library.countLabel
import anystream.routing.Routes
import anystream.screens.settings.sections.isUnknownAddress
import anystream.screens.settings.settingsAddress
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
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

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
        isMissing?.isFailure == true -> ErrorState("Couldn't load this library") { attempt++ }
        isMissing?.getOrNull() == true -> LibraryNotFound()
        else -> LibraryLoading()
    }
}

@Composable
private fun LibraryLoading() {
    Div({ classes("as-library") }) {
        Div({
            classes("as-page-header")
            attr("aria-hidden", "true")
        }) { Div({ classes("as-title-skeleton", "as-shimmer") }) }
        CardGridSkeleton(isSquare = false)
    }
}

@Composable
private fun LibraryNotFound() {
    val router = Router.current
    EmptyState(
        icon = "bi-folder2-open",
        title = "This library doesn't exist",
        body = "It may have been removed from the server.",
        action = EmptyAction("Go to home") { router.navigate("/home") },
    )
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
    val filterRequest = client.library.filters(library.id)
    val filters = filterRequest.latest()
    // Older servers have no filters and ignore the order. Any other failure says nothing about that.
    val hasNoFilters by produceState(false, filterRequest) {
        value = try {
            filterRequest.get()
            false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            e.isUnknownAddress
        }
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
        LibraryHeader(library, total, query, filters, isSupported = filters != null || !hasNoFilters, ::setQuery)
        when {
            total == null && titles.hasFailed -> ErrorState("Couldn't load this library", onRetry = refresh)
            total == 0 -> NoMatches { setQuery(query.withoutFilters()) }
            else -> key(titles) { WithLetters(library.id, query, titles) { TitleGrid(titles, states, selection) } }
        }
        if (total != null && titles.hasFailed) ErrorBar("Some titles couldn't be loaded.", refresh)
        if (total != null) {
            SelectionBar(
                selection = selection,
                loaded = titles.loaded.map(MediaItem::mediaId),
                total = total,
                states = states,
                hasMovies = library.mediaKind == MediaKind.MOVIE,
                hasShows = library.mediaKind == MediaKind.TV,
            )
        }
    }
}

@Composable
internal fun NoMatches(onClear: () -> Unit) {
    Div({ attr("role", "status") }) {
        EmptyState("bi-sliders", "Nothing matches these filters", action = EmptyAction("Clear filters", onClick = onClear))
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
        CardGridSkeleton(isSquare)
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
private fun CardGridSkeleton(isSquare: Boolean) {
    Div({
        classes("as-library-loading")
        attr("role", "status")
        attr("aria-label", "Loading")
    }) { repeat(40) { PosterCardSkeleton(isSquare = isSquare) } }
}

/** @param isSupported whether the server can order and filter the library. */
@Composable
private fun LibraryHeader(
    library: Library,
    total: Int?,
    query: LibraryQuery,
    filters: LibraryFilters?,
    isSupported: Boolean,
    onQueryChange: (LibraryQuery) -> Unit,
) {
    val randomPlayer = rememberWebRandomPlayer()
    val choices = filters ?: LibraryFilters()
    val count = total?.let(library::countLabel)
    PageHeader(library.name, count.orEmpty()) {
        if (choices.hasCollections) {
            CardLink("/${Routes.Collections(library.id).path}", {
                classes("as-btn-secondary", "as-toolbar-button", "as-toolbar-start")
                attr("aria-label", "Collections")
            }) {
                BiIcon(COLLECTION_ICON)
                Span({ classes("as-toolbar-label") }) { Text("Collections") }
            }
        }
        if (isSupported || query != LibraryQuery()) {
            LibraryToolbar(library.mediaKind, query, choices, onQueryChange, resultLabel = count.takeIf { total != 0 })
        }
        if (isSupported) IconButton("bi-shuffle", "Play a random title") { randomPlayer.play(library.id, query) }
        OverflowMenu(listOf(listOfNotNull(rememberLibraryPin(library)?.menuItem())))
    }
    if (query.isFiltered) {
        Div({ classes("as-library-filters") }) {
            ActiveFilters(library.mediaKind, query, choices, onQueryChange) {
                if (choices.hasCollections) SaveAsCollection(library.id, query)
            }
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
        classes("as-chip-action")
        attr("type", "button")
        onClick { isOpen = true }
    }) { Text("Save as collection") }
    if (!isOpen) return
    PlaylistNameDialog(
        title = "Save as collection",
        confirmLabel = "Save",
        onConfirm = { name ->
            scope.launch {
                try {
                    val collection = client.collections.create(CollectionBody(name, filter = CollectionFilter(libraryId, query)))
                    val action = ToastAction("Open", "/${Routes.Collection(collection.id).path}")
                    toaster.show("$name was added to your collections", ToastLevel.Success, action = action)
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

private data class LibraryEmptyConfig(
    val icon: String,
    /** What will be in there. */
    val content: String,
    val advice: String,
)

private fun configFor(mediaKind: MediaKind): LibraryEmptyConfig =
    when (mediaKind) {
        MediaKind.MOVIE -> LibraryEmptyConfig("bi-film", "movies", "AnyStream adds the artwork and details.")

        MediaKind.TV -> LibraryEmptyConfig("bi-tv", "shows", "AnyStream organizes the episodes and adds artwork.")

        MediaKind.MUSIC -> LibraryEmptyConfig("bi-music-note-beamed", "music", "AnyStream organizes it by artist and album.")

        MediaKind.AUDIOBOOK -> LibraryEmptyConfig(
            icon = "bi-headphones",
            content = "audiobooks",
            advice = "Use one file or folder per book, like Author/Series/Title.",
        )

        MediaKind.BOOK -> LibraryEmptyConfig("bi-book", "books", "AnyStream organizes them by author and series.")

        else -> LibraryEmptyConfig("bi-folder2-open", mediaKind.libraryName.lowercase(), "Everything in it appears here.")
    }

@Composable
internal fun LibraryEmpty(
    library: Library,
    actions: (@Composable () -> Unit)? = null,
) {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    val permissions by remember {
        client.user.permissions
    }.collectAsState(client.user.userPermissions())
    val canConfigure = Permission.check(Permission.ConfigureSystem, permissions.orEmpty())
    val config = remember(library.mediaKind) { configFor(library.mediaKind) }

    Div({ classes("overflow-auto") }) {
        PageHeader(library.name, actions = actions)
        EmptyState(
            icon = config.icon,
            title = "No ${config.content} yet",
            body = if (canConfigure) {
                "Add a folder with ${config.content}. ${config.advice}"
            } else {
                "New titles appear here once they're added to the server."
            },
            action = EmptyAction("Add a folder", icon = "bi-plus-lg") { router.navigate(settingsAddress("libraries")) }
                .takeIf { canConfigure },
        )
    }
}
