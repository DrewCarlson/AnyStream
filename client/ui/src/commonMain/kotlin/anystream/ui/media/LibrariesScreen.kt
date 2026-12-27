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
package anystream.ui.media

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.api.MusicTrack
import anystream.presentation.audiobook.AudiobookLibraryScreenModel
import anystream.presentation.books.BookLibraryScreenModel
import anystream.presentation.core.ScreenModel
import anystream.presentation.library.LibrariesScreenModel
import anystream.presentation.library.LibraryList
import anystream.presentation.library.LibraryListModel
import anystream.presentation.library.LibraryScreenModel
import anystream.presentation.library.LibraryTileModel
import anystream.presentation.music.MusicLibraryScreenModel
import anystream.routing.Routes
import anystream.ui.audiobook.AudiobookLibraryScreen
import anystream.ui.books.BookLibraryScreen
import anystream.ui.components.MediaImage
import anystream.ui.components.MessageBar
import anystream.ui.components.RefreshBox
import anystream.ui.components.RefreshButton
import anystream.ui.components.ScreenHeader
import anystream.ui.components.Skeleton
import anystream.ui.components.SkeletonBox
import anystream.ui.components.gridPadding
import anystream.ui.components.icon
import anystream.ui.components.pressScale
import anystream.ui.music.MusicLibraryScreen
import anystream.ui.music.ScrollToTopEffect
import anystream.ui.music.cardMotion
import anystream.ui.music.withTextSize
import anystream.ui.settings.NavigationRow
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsMessage
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.focusHighlight
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.scrollsToEnds
import anystream.ui.util.windowSize
import kotlinx.coroutines.flow.Flow

private val TILE_HEIGHT = 112.dp
private val COVER_HEIGHT = 69.dp
private val COVER_WIDTH = 46.dp
private val SQUARE_COVER_WIDTH = 58.dp

/** What the covers of a tile take of its width, the outer ones are partly hidden. */
private val COVERS_WIDTH = 88.dp

/**
 * The root of the Library tab: all libraries with the lists of the user below them, or the only library.
 *
 * @param playingId the audiobook in the player.
 * @param onPlayTracks for what was listened to in the only library.
 */
@Composable
internal fun LibrariesScreen(
    model: LibrariesScreenModel,
    playingId: MetadataId?,
    onOpen: (Routes) -> Unit,
    scrollToTopRequests: Flow<Unit>,
    modifier: Modifier = Modifier,
    onPlayTracks: (tracks: List<MusicTrack>, startIndex: Int) -> Unit = { _, _ -> },
) {
    val onlyLibrary = model.onlyLibrary
    if (onlyLibrary == null) {
        AllLibraries(model, onOpen, scrollToTopRequests, modifier)
    } else {
        OnlyLibrary(onlyLibrary, model.lists, playingId, onOpen, onPlayTracks, scrollToTopRequests, modifier)
    }
}

@Composable
private fun OnlyLibrary(
    model: ScreenModel,
    lists: List<LibraryListModel>,
    playingId: MetadataId?,
    onOpen: (Routes) -> Unit,
    onPlayTracks: (tracks: List<MusicTrack>, startIndex: Int) -> Unit,
    scrollToTopRequests: Flow<Unit>,
    modifier: Modifier = Modifier,
) {
    /** Without [builtIn], which the screen of the library links to by itself. */
    @Composable
    fun links(builtIn: LibraryList? = null) =
        remember(lists, builtIn, onOpen) {
            lists.map(LibraryListModel::list).filter { it != builtIn }.map { LibraryLink(it.label, it.icon) { onOpen(it.route) } }
        }

    when (model) {
        is LibraryScreenModel -> LibraryScreen(
            model = model,
            onMediaClick = { onOpen(Routes.Details(it)) },
            onPlayMediaClick = { onOpen(Routes.Player(it)) },
            onBackClick = null,
            modifier = modifier,
            onCollectionsClick = { onOpen(Routes.Collections(it)) },
            links = links(),
            scrollToTopRequests = scrollToTopRequests,
        )

        is MusicLibraryScreenModel -> MusicLibraryScreen(
            model = model,
            onAlbumClick = { onOpen(Routes.Album(it)) },
            onArtistClick = { onOpen(Routes.Artist(it)) },
            onPlaylistsClick = { onOpen(Routes.MusicPlaylists) },
            onBackClick = null,
            modifier = modifier,
            onPlay = onPlayTracks,
            links = links(LibraryList.MUSIC_PLAYLISTS),
            scrollToTopRequests = scrollToTopRequests,
        )

        is AudiobookLibraryScreenModel -> AudiobookLibraryScreen(
            model = model,
            playingId = playingId,
            onBookClick = { onOpen(Routes.Audiobook(it)) },
            onGroupClick = { onOpen(Routes.AudiobookGroup(it.libraryId, it.name, it.isSeries)) },
            onPodcastsClick = { onOpen(Routes.Podcasts) },
            onBackClick = null,
            modifier = modifier,
            links = links(LibraryList.PODCASTS),
            scrollToTopRequests = scrollToTopRequests,
        )

        is BookLibraryScreenModel -> BookLibraryScreen(
            model = model,
            onBookClick = { onOpen(Routes.Book(it)) },
            onSeriesClick = { libraryId, name -> onOpen(Routes.BookSeries(libraryId, name)) },
            onBackClick = null,
            modifier = modifier,
            links = links(),
            scrollToTopRequests = scrollToTopRequests,
        )

        else -> error("Unknown library: $model")
    }
}

@Composable
private fun AllLibraries(
    model: LibrariesScreenModel,
    onOpen: (Routes) -> Unit,
    scrollToTopRequests: Flow<Unit>,
    modifier: Modifier = Modifier,
) {
    val state = rememberLazyGridState()
    ScrollToTopEffect(state, scrollToTopRequests)
    val libraries = model.libraries
    val spacing = windowSize.cardSpacing
    Column(modifier.fillMaxSize()) {
        ScreenHeader("Library", onBackClick = null) { RefreshButton(model.isRefreshing, model.onRefresh) }
        RefreshBox(isRefreshing = model.isRefreshing, onRefresh = model.onRefresh) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(150.dp.withTextSize()),
                state = state,
                modifier = Modifier.fillMaxSize().scrollsToEnds(state),
                verticalArrangement = Arrangement.spacedBy(spacing),
                horizontalArrangement = Arrangement.spacedBy(spacing),
                contentPadding = gridPadding(),
            ) {
                if (libraries.isNullOrEmpty()) {
                    // The lists stay in reach, what is saved plays without the server.
                    item(key = "state", span = { GridItemSpan(maxLineSpan) }) {
                        when {
                            model.hasFailed -> RetryMessage("Couldn't load your libraries.", model.onRefresh, isFirst = true)
                            libraries == null -> LoadingTiles()
                            else -> SettingsMessage("There are no libraries yet.")
                        }
                    }
                } else {
                    itemsIndexed(
                        items = libraries,
                        key = { _, tile -> tile.library.id.toString() },
                        // The last one fills a row of two on phones.
                        span = { index, _ ->
                            GridItemSpan(if (maxLineSpan == 2 && index == libraries.lastIndex && index % 2 == 0) 2 else 1)
                        },
                        contentType = { _, _ -> "library" },
                    ) { index, tile ->
                        LibraryTile(
                            tile = tile,
                            onClick = { onOpen(Routes.Library(tile.library.id)) },
                            isFirst = index == 0,
                            modifier = Modifier.cardMotion(),
                        )
                    }
                }
                item(key = "lists", contentType = "lists", span = { GridItemSpan(maxLineSpan) }) { Lists(model.lists, onOpen) }
            }
            MessageBar(
                message = model.message,
                onDismiss = model.onMessageShown,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = navigationBarHeight()),
            )
        }
    }
}

@Composable
private fun LibraryTile(
    tile: LibraryTileModel,
    onClick: () -> Unit,
    isFirst: Boolean,
    modifier: Modifier = Modifier,
) {
    val interactions = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .focusHighlight(isFirst, scale = 1.03f)
            .pressScale(interactions, Corners.large)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(
                interactionSource = interactions,
                indication = ripple(focusRingShape = Corners.large),
                onClickLabel = "Open library",
                role = Role.Button,
                onClick = onClick,
            ).heightIn(min = TILE_HEIGHT),
    ) {
        Box(Modifier.matchParentSize().clearAndSetSemantics {}) {
            if (tile.coverIds.isEmpty()) {
                Icon(
                    imageVector = tile.library.mediaKind.icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(Space.m).size(40.dp),
                )
            } else {
                Covers(tile.coverIds, isSquare = tile.library.mediaKind == MediaKind.MUSIC || tile.library.mediaKind == MediaKind.AUDIOBOOK)
            }
        }
        Column(
            modifier = Modifier.padding(horizontal = Space.m, vertical = Space.s),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(tile.library.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            tile.countLabel?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = COVERS_WIDTH - Space.m),
                )
            }
        }
    }
}

/** Like cards in a hand, the bottom of the tile cuts them off. */
@Composable
private fun BoxScope.Covers(
    coverIds: List<MetadataId>,
    isSquare: Boolean,
) {
    val images = LocalImageProvider.current
    val width = if (isSquare) SQUARE_COVER_WIDTH else COVER_WIDTH
    val height = if (isSquare) SQUARE_COVER_WIDTH else COVER_HEIGHT
    // The newest one is on top at the start.
    coverIds.indices.reversed().forEach { index ->
        val id = coverIds[index]
        MediaImage(
            urls = remember(id) { listOf(images.url("poster", id, 300)) },
            title = "",
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .graphicsLayer {
                    val step = (COVERS_WIDTH - width) / 2
                    translationX = -(Space.xs + step * (coverIds.lastIndex - index)).toPx()
                    translationY = (if (index == 1) Space.xs else Space.s).toPx()
                    rotationZ = (index - (coverIds.size - 1) / 2f) * 7f
                }.size(width, height)
                .clip(Corners.small),
        )
    }
}

@Composable
private fun LoadingTiles() {
    Skeleton {
        Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
            repeat(2) {
                Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    repeat(2) { SkeletonBox(Modifier.weight(1f).height(TILE_HEIGHT), Corners.large) }
                }
            }
        }
    }
}

@Composable
private fun Lists(
    lists: List<LibraryListModel>,
    onOpen: (Routes) -> Unit,
) {
    if (lists.isEmpty()) return
    Column(Modifier.widthIn(max = 720.dp).padding(top = Space.m), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Text("Your lists", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        Column(Modifier.clip(Corners.medium).background(MaterialTheme.colorScheme.surfaceContainer)) {
            lists.forEach { model ->
                NavigationRow(
                    label = model.list.label,
                    onClick = { onOpen(model.list.route) },
                    modifier = Modifier.semantics { model.spokenBadge?.let { stateDescription = it } },
                    icon = model.list.icon,
                    description = model.detail,
                    badge = model.badge,
                )
            }
        }
    }
}
