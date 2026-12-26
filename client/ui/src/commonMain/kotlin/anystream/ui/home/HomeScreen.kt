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
package anystream.ui.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.models.*
import anystream.presentation.home.*
import anystream.presentation.media.MediaCardModel
import anystream.ui.components.*
import anystream.ui.components.RefreshButton
import anystream.ui.theme.Corners
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.util.BackHandler
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.TV_MARGIN
import anystream.ui.util.WindowSize
import anystream.ui.util.prefersReducedMotion
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin
import anystream.ui.util.scrollsToEnds
import anystream.ui.util.windowSize
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** On TVs nearly two rows fit below the top of the screen, which stays while the rows move. */
private val TV_ROWS_HEIGHT = 372.dp

private val rowSpacing: Dp
    @Composable get() = if (LocalKeyFocus.current.isTelevision) Space.s else Space.m

/** Of the featured title, the first row has to stay in sight. */
@Composable
private fun heroHeight(screenHeight: Dp): Dp =
    (screenHeight * 0.55f).coerceIn(200.dp, if (windowSize >= WindowSize.EXPANDED) 600.dp else 480.dp)

@Composable
fun HomeScreen(
    model: HomeScreenModel,
    onMetadataClick: (metadataId: MetadataId) -> Unit,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    onViewLibraryClick: (libraryId: LibraryId) -> Unit,
    scrollToTopRequests: Flow<Unit>,
    modifier: Modifier = Modifier,
    onAlbumClick: (metadataId: MetadataId) -> Unit = {},
    onAudiobookClick: (bookId: MetadataId) -> Unit = {},
    onAudiobookDetailsClick: (bookId: MetadataId) -> Unit = {},
    onBookClick: (metadataId: MetadataId) -> Unit = {},
    onSettingsClick: () -> Unit = {},
    onWatchlistClick: (() -> Unit)? = null,
) {
    val isStill = prefersReducedMotion()
    // Updates of the same kind of content must not reset the scroll position.
    AnimatedContent(
        targetState = model,
        transitionSpec = {
            if (isStill) {
                EnterTransition.None togetherWith ExitTransition.None
            } else {
                fadeIn(Motion.enter()) togetherWith fadeOut(Motion.exit())
            }
        },
        contentKey = { it::class },
    ) { currentModel ->
        when (currentModel) {
            is HomeScreenModel.Loading -> {
                HomeSkeleton(modifier)
            }

            is HomeScreenModel.Loaded -> {
                HomeScreenContent(
                    model = currentModel,
                    onMetadataClick = onMetadataClick,
                    onPlayClick = onPlayClick,
                    onViewLibraryClick = onViewLibraryClick,
                    onAlbumClick = onAlbumClick,
                    onAudiobookClick = onAudiobookClick,
                    onAudiobookDetailsClick = onAudiobookDetailsClick,
                    onBookClick = onBookClick,
                    onSettingsClick = onSettingsClick,
                    onWatchlistClick = onWatchlistClick,
                    scrollToTopRequests = scrollToTopRequests,
                    modifier = modifier,
                )
            }

            is HomeScreenModel.LoadingFailed -> {
                ErrorState(
                    modifier = modifier,
                    message = "Couldn't load your home screen.",
                    onRetry = currentModel.onRetry,
                    onDownloadsClick = currentModel.onDownloadsClicked,
                )
            }

            HomeScreenModel.Empty -> {
                EmptyState(
                    modifier = modifier,
                    message = "Movies, shows, music and books appear here once they're on your server.",
                    icon = Icons.Rounded.VideoLibrary,
                )
            }
        }
    }
}

/** The shapes of [HomeScreenContent]. */
@Composable
private fun HomeSkeleton(modifier: Modifier = Modifier) {
    val isTelevision = LocalKeyFocus.current.isTelevision
    Skeleton(modifier.fillMaxSize().clipToBounds()) {
        BoxWithConstraints {
            val widths = cardWidths(if (isTelevision) null else maxWidth)
            val topHeight = if (isTelevision) maxHeight - TV_ROWS_HEIGHT else heroHeight(maxHeight)
            Column(
                modifier = Modifier.wrapContentHeight(Alignment.Top, unbounded = true),
                verticalArrangement = Arrangement.spacedBy(rowSpacing),
            ) {
                Column(
                    modifier = Modifier
                        .height(topHeight)
                        .padding(start = screenMargin, bottom = Space.xs),
                    verticalArrangement = Arrangement.spacedBy(Space.s, Alignment.Bottom),
                ) {
                    SkeletonBox(Modifier.size(width = 240.dp, height = 32.dp))
                    SkeletonBox(Modifier.size(width = 160.dp, height = 14.dp))
                    if (!isTelevision) SkeletonBox(Modifier.size(width = 160.dp, height = 48.dp), Corners.full)
                }
                SkeletonRow(cardWidth = widths.still, aspectRatio = 16f / 9f)
                SkeletonRow(cardWidth = widths.poster)
            }
        }
    }
}

// The rows scroll behind the bars, so only their end keeps the space of the modifier free.
@Suppress("ktlint:compose:modifier-not-used-at-root")
@Composable
private fun HomeScreenContent(
    model: HomeScreenModel.Loaded,
    onMetadataClick: (metadataId: MetadataId) -> Unit,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    onViewLibraryClick: (LibraryId) -> Unit,
    onAlbumClick: (metadataId: MetadataId) -> Unit,
    onAudiobookClick: (bookId: MetadataId) -> Unit,
    onAudiobookDetailsClick: (bookId: MetadataId) -> Unit,
    onBookClick: (metadataId: MetadataId) -> Unit,
    onSettingsClick: () -> Unit,
    onWatchlistClick: (() -> Unit)?,
    scrollToTopRequests: Flow<Unit>,
    modifier: Modifier = Modifier,
) {
    // TVs keep all rows, because the focus can only move to and return to what is there.
    val isTelevision = LocalKeyFocus.current.isTelevision
    val scrollState = rememberScrollState()
    val listState = rememberLazyListState()
    val isStill = prefersReducedMotion()
    LaunchedEffect(scrollToTopRequests, isStill) {
        // Touching the screen cancels the scrolling, but not listening for the next request.
        scrollToTopRequests.collect {
            launch {
                when {
                    isTelevision -> if (isStill) scrollState.scrollTo(0) else scrollState.animateScrollTo(0)
                    isStill -> listState.scrollToItem(0)
                    else -> listState.animateScrollToItem(0)
                }
            }
        }
    }
    var menuCard by remember { mutableStateOf<MediaCardModel?>(null) }
    val actions = remember(
        onMetadataClick,
        onPlayClick,
        onViewLibraryClick,
        onAlbumClick,
        onAudiobookClick,
        onAudiobookDetailsClick,
        onBookClick,
        onWatchlistClick,
    ) {
        HomeActions(
            onMetadataClick = onMetadataClick,
            onPlayClick = onPlayClick,
            onViewLibraryClick = onViewLibraryClick,
            onAlbumClick = onAlbumClick,
            onAudiobookClick = onAudiobookClick,
            onAudiobookDetailsClick = onAudiobookDetailsClick,
            onBookClick = onBookClick,
            onMenuClick = { menuCard = it },
            onWatchlistClick = onWatchlistClick,
        )
    }
    val statusBarHeight = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    RefreshBox(
        isRefreshing = model.isRefreshing,
        onRefresh = model.onRefresh,
        indicatorPadding = statusBarHeight,
    ) {
        when {
            model.sections.isEmpty() -> {
                EmptyState(
                    message = "The rows on your home screen are empty.",
                    icon = Icons.Rounded.VisibilityOff,
                    actionLabel = "Choose rows",
                    onAction = onSettingsClick,
                    modifier = modifier,
                )
            }

            isTelevision -> {
                TelevisionHome(model.sections, actions, scrollState, modifier)
                RefreshButton(
                    isRefreshing = model.isRefreshing,
                    onRefresh = model.onRefresh,
                    modifier = Modifier.align(Alignment.TopEnd).padding(top = TV_MARGIN, end = screenEndMargin - Space.s),
                )
            }

            else -> {
                val featured = model.featured
                val sections = remember(model.sections, featured) { model.sections.withoutFeatured(featured) }
                BoxWithConstraints {
                    val minHeroHeight = heroHeight(maxHeight)
                    val widths = cardWidths(maxWidth)
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().scrollsToEnds(listState),
                        verticalArrangement = Arrangement.spacedBy(rowSpacing),
                    ) {
                        item(key = "top") {
                            if (featured == null) {
                                // Only a picture is meant to be behind the status bar.
                                Spacer(Modifier.height(statusBarHeight))
                            } else {
                                HomeHero(
                                    card = featured,
                                    minHeight = minHeroHeight,
                                    onPlayClick = onPlayClick,
                                    onDetailsClick = onMetadataClick,
                                    onMenuClick = if (featured.actions.isEmpty()) null else ({ actions.onMenuClick(featured) }),
                                    scrolled = { if (listState.firstVisibleItemIndex == 0) listState.firstVisibleItemScrollOffset else 0 },
                                )
                            }
                        }
                        itemsIndexed(sections, key = { _, section -> section.key }, contentType = { _, _ -> "row" }) { index, section ->
                            CardRow(
                                section = section,
                                widths = widths,
                                actions = actions,
                                isFirst = index == 0 && featured == null,
                                returns = 0,
                                onFocus = {},
                            )
                        }
                        item(key = "end") {
                            // Keeps the space of the bars free.
                            Spacer(modifier.height(Space.l))
                        }
                    }
                }
            }
        }
        MessageBar(
            message = model.message,
            onDismiss = model.onMessageShown,
            modifier = modifier.align(Alignment.BottomCenter),
            onUndo = model.onUndo,
        )
    }
    MediaMenu(
        card = menuCard,
        onDismiss = { menuCard = null },
        onPlayClick = onPlayClick,
        onMetadataClick = onMetadataClick,
        onChange = model.onChange,
    )
}

/** The rows move below the top of the screen, which tells about the card with the focus. */
@Composable
private fun BoxScope.TelevisionHome(
    sections: List<HomeSection>,
    actions: HomeActions,
    scrollState: ScrollState,
    modifier: Modifier = Modifier,
) {
    val firstCard = sections.first().run { key to items.first().id }
    // A row and what has the focus in it. It stays while the focus is in the navigation.
    var focused by remember { mutableStateOf<Pair<Any, MetadataId>?>(null) }
    var hasFocus by remember { mutableStateOf(false) }
    var returns by remember { mutableIntStateOf(0) }
    val hero = remember(sections) {
        derivedStateOf {
            val (key, id) = focused ?: firstCard
            sections.firstOrNull { it.key == key }?.heroOf(id) ?: sections.first().heroOf(firstCard.second)
        }
    }
    ReturnToFirstCard(isEnabled = { hasFocus && focused != null && focused != firstCard }, onReturn = { returns += 1 })
    TelevisionBackdrop({ hero.value }, Modifier.align(Alignment.TopEnd).fillMaxWidth(0.75f).aspectRatio(16f / 9f))
    Column(modifier.fillMaxSize().onFocusChanged { hasFocus = it.hasFocus }) {
        Box(Modifier.weight(1f).fillMaxWidth(0.6f), contentAlignment = Alignment.BottomStart) {
            TelevisionHero({ hero.value }, Modifier.fillMaxHeight())
        }
        Column(
            modifier = Modifier.height(TV_ROWS_HEIGHT).scrollsToEnds(scrollState).verticalScroll(scrollState),
            verticalArrangement = Arrangement.spacedBy(rowSpacing),
        ) {
            val widths = cardWidths(available = null)
            sections.forEachIndexed { index, section ->
                key(section.key) {
                    CardRow(
                        section = section,
                        widths = widths,
                        actions = actions,
                        isFirst = index == 0,
                        returns = if (index == 0) returns else 0,
                        onFocus = { focused = section.key to it },
                    )
                }
            }
        }
    }
}

/** Back only leaves the screen from its start. Reads [isEnabled] in here, because it changes while the focus moves. */
@Composable
private fun ReturnToFirstCard(
    isEnabled: () -> Boolean,
    onReturn: () -> Unit,
) {
    BackHandler(enabled = isEnabled(), onBack = onReturn)
}

/** What is at the top isn't repeated in the row below, which goes on from there. */
internal fun List<HomeSection>.withoutFeatured(featured: MediaCardModel?): List<HomeSection> {
    if (featured == null) return this
    return mapNotNull { section ->
        if (!section.isWatching) return@mapNotNull section
        section.copy(cards = section.cards.filterNot { it.metadataId == featured.metadataId }).takeIf { it.items.isNotEmpty() }
    }
}

/** A collection and a playlist can have the same name, and rows of older servers have no id. */
private val HomeSection.key: Any
    get() = rowId to title

private fun HomeSection.heroOf(id: MetadataId): HeroContent? =
    when (val item = items.firstOrNull { it.id == id }) {
        null -> null
        is HomeItem.Title -> item.card.toHero()
        is HomeItem.Album -> item.album.toHero()
        is HomeItem.Read -> item.book.toHero()
    }
