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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.models.*
import anystream.presentation.home.*
import anystream.presentation.media.MediaCardModel
import anystream.ui.books.BookCard
import anystream.ui.components.*
import anystream.ui.components.POSTER_ASPECT_RATIO
import anystream.ui.components.SectionHeader
import anystream.ui.media.CardColor
import anystream.ui.music.AlbumCard
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.FocusedInPlace
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.WindowSize
import anystream.ui.util.focusHighlight
import anystream.ui.util.keepsFocusInside
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin
import anystream.ui.util.windowSize
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** On TVs one row with its title and the captions fits below the top of the screen, which stays while the rows move. */
private val TV_ROWS_HEIGHT = 290.dp
private val TV_POSTER_WIDTH = 120.dp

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
    onBookClick: (metadataId: MetadataId) -> Unit = {},
    onSettingsClick: () -> Unit = {},
) {
    // Updates of the same kind of content must not reset the scroll position.
    AnimatedContent(model, contentKey = { it::class }) { currentModel ->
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
                    onBookClick = onBookClick,
                    onSettingsClick = onSettingsClick,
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
                    message = "Movies, shows, music and books appear here once your server has some.",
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
            val topHeight = if (isTelevision) maxHeight - TV_ROWS_HEIGHT else heroHeight(maxHeight)
            Column(
                modifier = Modifier.wrapContentHeight(Alignment.Top, unbounded = true),
                verticalArrangement = Arrangement.spacedBy(Space.m),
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
                SkeletonRow(cardWidth = windowSize.stillWidth, aspectRatio = 16f / 9f)
                SkeletonRow()
            }
        }
    }
}

@Composable
private fun HomeScreenContent(
    model: HomeScreenModel.Loaded,
    onMetadataClick: (metadataId: MetadataId) -> Unit,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    onViewLibraryClick: (LibraryId) -> Unit,
    onAlbumClick: (metadataId: MetadataId) -> Unit,
    onAudiobookClick: (bookId: MetadataId) -> Unit,
    onBookClick: (metadataId: MetadataId) -> Unit,
    onSettingsClick: () -> Unit,
    scrollToTopRequests: Flow<Unit>,
    modifier: Modifier = Modifier,
) {
    val scrollState = rememberScrollState()
    val isTelevision = LocalKeyFocus.current.isTelevision
    LaunchedEffect(scrollToTopRequests) {
        // Touching the screen cancels the scrolling, but not listening for the next request.
        scrollToTopRequests.collect { launch { scrollState.animateScrollTo(0) } }
    }
    var menuCard by remember { mutableStateOf<MediaCardModel?>(null) }
    // A row and what has the focus in it.
    var focused by remember { mutableStateOf<Pair<Any, MetadataId>?>(null) }
    val rows = @Composable {
        model.sections.forEachIndexed { index, section ->
            key(section.key) {
                CardSection(
                    section = section,
                    isFirst = index == 0 && (isTelevision || model.featured == null),
                    onFocus = { focused = section.key to it },
                    onMetadataClick = onMetadataClick,
                    onPlayClick = onPlayClick,
                    onViewLibraryClick = onViewLibraryClick,
                    onAlbumClick = onAlbumClick,
                    onAudiobookClick = onAudiobookClick,
                    onBookClick = onBookClick,
                    onMenuClick = { menuCard = it },
                )
            }
        }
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
                    message = "There is nothing in the rows of your home screen.",
                    icon = Icons.Rounded.VisibilityOff,
                    actionLabel = "Choose rows",
                    onAction = onSettingsClick,
                    modifier = modifier,
                )
            }

            isTelevision -> {
                val hero = focused?.let { (key, id) -> model.sections.firstOrNull { it.key == key }?.heroOf(id) }
                    ?: model.sections.first().let { section -> section.firstId?.let(section::heroOf) }
                if (hero != null) {
                    TelevisionBackdrop(hero, Modifier.align(Alignment.TopEnd).fillMaxWidth(0.75f).aspectRatio(16f / 9f))
                }
                Column(modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxWidth(0.6f), contentAlignment = Alignment.BottomStart) {
                        if (hero != null) TelevisionHero(hero, Modifier.fillMaxHeight())
                    }
                    Column(
                        modifier = Modifier.height(TV_ROWS_HEIGHT).verticalScroll(scrollState),
                        verticalArrangement = Arrangement.spacedBy(Space.m),
                    ) { rows() }
                }
            }

            else -> {
                BoxWithConstraints {
                    val minHeroHeight = heroHeight(maxHeight)
                    Column(
                        modifier = Modifier
                            .verticalScroll(scrollState)
                            .then(modifier) // NOTE: Applied after scroll for haze effect
                            .padding(bottom = Space.m),
                        verticalArrangement = Arrangement.spacedBy(Space.m),
                    ) {
                        val featured = model.featured
                        if (featured == null) {
                            // Only a picture is meant to be behind the status bar.
                            Spacer(Modifier.height(statusBarHeight))
                        } else {
                            HomeHero(featured, minHeroHeight, onPlayClick, onMetadataClick)
                        }
                        rows()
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

/** A collection and a playlist can have the same name, and rows of older servers have no id. */
private val HomeSection.key: Any
    get() = rowId to title

private val HomeSection.firstId: MetadataId?
    get() = cards.firstOrNull()?.metadataId ?: albums.firstOrNull()?.id ?: books.firstOrNull()?.id

private fun HomeSection.heroOf(id: MetadataId): HeroContent? =
    cards.firstOrNull { it.metadataId == id }?.toHero()
        ?: albums.firstOrNull { it.id == id }?.toHero()
        ?: books.firstOrNull { it.id == id }?.toHero()

@Composable
private fun CardSection(
    section: HomeSection,
    isFirst: Boolean,
    onFocus: (MetadataId) -> Unit,
    onMetadataClick: (metadataId: MetadataId) -> Unit,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    onViewLibraryClick: (LibraryId) -> Unit,
    onAlbumClick: (metadataId: MetadataId) -> Unit,
    onAudiobookClick: (bookId: MetadataId) -> Unit,
    onBookClick: (metadataId: MetadataId) -> Unit,
    onMenuClick: (MediaCardModel) -> Unit,
) {
    val library = section.library
    val libraryLabel = when (library?.mediaKind) {
        MediaKind.TV -> "All shows"
        MediaKind.MUSIC -> "All music"
        MediaKind.BOOK -> "All books"
        else -> "All movies"
    }
    val onLibraryClick = library?.let { { onViewLibraryClick(it.id) } }
    val isTelevision = LocalKeyFocus.current.isTelevision
    val size = windowSize
    val posterWidth = if (isTelevision) TV_POSTER_WIDTH else size.posterWidth
    val listState = rememberLazyListState()
    val firstId = section.firstId
    // Saved, because a card moves to the start while it is watched in the player.
    var shownFirstId by rememberSaveable { mutableStateOf(firstId?.value) }
    var focusedId by rememberSaveable { mutableStateOf<String?>(null) }

    fun Modifier.remembersFocus(id: MetadataId) =
        onFocusChanged {
            if (!it.hasFocus) return@onFocusChanged
            focusedId = id.value
            onFocus(id)
        }
    SideEffect {
        // The row follows the card at its start, which would leave a new first card out of sight.
        if (shownFirstId != firstId?.value && (listState.firstVisibleItemIndex == 0 || focusedId == firstId?.value)) {
            listState.requestScrollToItem(0)
        }
        shownFirstId = firstId?.value
    }
    Column {
        SectionHeader(section.title, linkLabel = libraryLabel, onClick = onLibraryClick)
        FocusedInPlace {
            LazyRow(
                modifier = Modifier.keepsFocusInside().focusRestorer(),
                state = listState,
                horizontalArrangement = Arrangement.spacedBy(size.cardSpacing),
                contentPadding = PaddingValues(start = screenMargin, end = screenEndMargin),
            ) {
                itemsIndexed(section.cards, key = { _, card -> card.metadataId.value }) { index, card ->
                    val cardModifier = Modifier.animateItem().remembersFocus(card.metadataId)
                    if (section.isWatching) {
                        WatchingCard(
                            card = card,
                            onPlayClick = onPlayClick,
                            onMenuClick = { onMenuClick(card) }.takeIf { card.actions.isNotEmpty() },
                            onAudiobookClick = onAudiobookClick,
                            width = size.stillWidth,
                            isFirst = isFirst && index == 0,
                            modifier = cardModifier,
                        )
                    } else {
                        PosterCard(
                            title = card.title,
                            mediaId = card.metadataId,
                            width = posterWidth,
                            onClick = { onMetadataClick(card.metadataId) },
                            onPlayClick = card.mediaLinkId?.let { { onPlayClick(it) } },
                            isFirst = isFirst && index == 0,
                            subtitle = card.subtitle,
                            state = card.state,
                            onMenuClick = { onMenuClick(card) }.takeIf { card.actions.isNotEmpty() },
                            modifier = cardModifier,
                        )
                    }
                }
                itemsIndexed(section.albums, key = { _, album -> album.id.value }) { index, album ->
                    AlbumCard(
                        album = album,
                        onAlbumClick = onAlbumClick,
                        modifier = Modifier.animateItem().remembersFocus(album.id),
                        width = posterWidth,
                        isFirst = isFirst && index == 0,
                    )
                }
                itemsIndexed(section.books, key = { _, book -> book.id.value }) { index, book ->
                    BookCard(
                        book = book,
                        onClick = onBookClick,
                        modifier = Modifier.animateItem().remembersFocus(book.id),
                        width = posterWidth,
                        isFirst = isFirst && index == 0,
                    )
                }
                if (isTelevision && onLibraryClick != null) {
                    item(key = "library") {
                        LibraryCard(
                            label = libraryLabel,
                            onClick = onLibraryClick,
                            aspectRatio = if (section.albums.isEmpty()) POSTER_ASPECT_RATIO else 1f,
                            modifier = Modifier.width(posterWidth),
                        )
                    }
                }
            }
        }
    }
}

/** The end of a row on TVs. */
@Composable
private fun LibraryCard(
    label: String,
    onClick: () -> Unit,
    aspectRatio: Float,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        shape = Corners.small,
        color = CardColor,
        modifier = modifier.aspectRatio(aspectRatio).focusHighlight(),
    ) {
        Column(
            modifier = Modifier.padding(Space.s),
            verticalArrangement = Arrangement.spacedBy(Space.xs, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null)
            Text(label, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        }
    }
}
