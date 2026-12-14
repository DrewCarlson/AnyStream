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
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import anystream.models.*
import anystream.presentation.home.*
import anystream.presentation.media.MediaCardModel
import anystream.ui.books.BookCard
import anystream.ui.components.*
import anystream.ui.components.POSTER_ASPECT_RATIO
import anystream.ui.media.CardColor
import anystream.ui.music.AlbumCard
import anystream.ui.util.FocusedInPlace
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.WindowSize
import anystream.ui.util.focusHighlight
import anystream.ui.util.isScreenReaderOn
import anystream.ui.util.keepsFocusInside
import anystream.ui.util.screenEndMargin
import anystream.ui.util.windowSize
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

private const val CAROUSEL_SIZE = 7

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
) {
    // Updates of the same kind of content must not reset the scroll position.
    AnimatedContent(model, contentKey = { it::class }) { currentModel ->
        when (currentModel) {
            is HomeScreenModel.Loading -> {
                StatusScreen(modifier = modifier)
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
                    scrollToTopRequests = scrollToTopRequests,
                    modifier = modifier,
                )
            }

            is HomeScreenModel.LoadingFailed -> {
                StatusScreen(
                    modifier = modifier,
                    message = "Couldn't load your home screen.",
                    onRetry = currentModel.onRetry,
                    onDownloadsClick = currentModel.onDownloadsClicked,
                )
            }

            HomeScreenModel.Empty -> {
                StatusScreen(
                    modifier = modifier,
                    message = "Your library is empty. Movies, shows, music and books will appear here once they are added.",
                )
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
    val statusBarHeight = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    RefreshBox(
        isRefreshing = model.isRefreshing,
        onRefresh = model.onRefresh,
        indicatorPadding = statusBarHeight,
    ) {
        BoxWithConstraints {
            // On small screens and in landscape, the rows below have to be in sight.
            val carouselHeight = (maxHeight * 0.55f).coerceIn(200.dp, if (windowSize >= WindowSize.EXPANDED) 520.dp else 375.dp)
            Column(
                modifier = Modifier
                    .verticalScroll(scrollState)
                    .then(modifier), // NOTE: Applied after scroll for haze effect
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val populars = remember(model.popular) {
                    model.popular.movies.keys
                        .take(CAROUSEL_SIZE)
                }
                if (populars.isEmpty()) {
                    // Only the carousel is meant to draw behind the status bar.
                    Spacer(Modifier.height(statusBarHeight))
                } else {
                    val pagerState = rememberPagerState { populars.size }
                    var isFocused by remember { mutableStateOf(false) }
                    Box(
                        modifier = Modifier
                            .height(carouselHeight)
                            .fillMaxWidth()
                            .onFocusChanged { isFocused = it.hasFocus },
                    ) {
                        MediaCarousel(
                            pagerState = pagerState,
                            movies = populars,
                            onClick = onMetadataClick,
                            isFirst = model.sections.isEmpty(),
                        )
                        PagerIndicator(count = populars.size, currentPage = pagerState.currentPage)
                    }
                    // A remote control or screen reader would open another movie than the one that was chosen.
                    val changesItself = !isFocused && !isTelevision && !isScreenReaderOn()
                    CarouselAutoPlayHandler(pagerState, populars.size, isEnabled = changesItself)
                }

                // Older servers can't do any of this.
                if (model.rows.isNotEmpty()) {
                    HomeActions(model, isFirst = model.sections.isEmpty() && populars.isEmpty())
                }

                model.sections.forEachIndexed { index, section ->
                    key(section.rowId, section.title) {
                        CardSection(
                            section = section,
                            isFirst = index == 0,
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

                Spacer(Modifier.height(8.dp))
            }
        }
        MessageBar(
            message = model.message,
            onDismiss = model.onMessageShown,
            modifier = modifier.align(Alignment.BottomCenter),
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

@Composable
private fun CardSection(
    section: HomeSection,
    isFirst: Boolean,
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
        MediaKind.TV -> "All Shows"
        MediaKind.MUSIC -> "All Music"
        MediaKind.BOOK -> "All Books"
        else -> "All Movies"
    }
    val onLibraryClick = library?.let { { onViewLibraryClick(it.id) } }
    val isTelevision = LocalKeyFocus.current.isTelevision
    val size = windowSize
    SectionHeader(
        title = section.title,
        ctaText = libraryLabel,
        // A button between the rows would be in the way of a remote control.
        onCtaClick = onLibraryClick.takeUnless { isTelevision },
    )
    val listState = rememberLazyListState()
    val firstId = section.cards.firstOrNull()?.metadataId ?: section.albums.firstOrNull()?.id ?: section.books.firstOrNull()?.id
    // Saved, because a card moves to the start while it is watched in the player.
    var shownFirstId by rememberSaveable { mutableStateOf(firstId?.value) }
    var focusedId by rememberSaveable { mutableStateOf<String?>(null) }
    SideEffect {
        // The row follows the card at its start, which would leave a new first card out of sight.
        if (shownFirstId != firstId?.value && (listState.firstVisibleItemIndex == 0 || focusedId == firstId?.value)) {
            listState.requestScrollToItem(0)
        }
        shownFirstId = firstId?.value
    }
    FocusedInPlace {
        LazyRow(
            modifier = Modifier.keepsFocusInside().focusRestorer(),
            state = listState,
            horizontalArrangement = Arrangement.spacedBy(size.cardSpacing),
            contentPadding = PaddingValues(start = 16.dp, end = screenEndMargin),
        ) {
            itemsIndexed(section.cards, key = { _, card -> card.metadataId.value }) { index, card ->
                val cardModifier = Modifier.animateItem().onFocusChanged { if (it.hasFocus) focusedId = card.metadataId.value }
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
                    modifier = Modifier.animateItem().onFocusChanged { if (it.hasFocus) focusedId = album.id.value },
                    width = size.posterWidth,
                    isFirst = isFirst && index == 0,
                )
            }
            itemsIndexed(section.books, key = { _, book -> book.id.value }) { index, book ->
                BookCard(
                    book = book,
                    onClick = onBookClick,
                    modifier = Modifier.animateItem().onFocusChanged { if (it.hasFocus) focusedId = book.id.value },
                    width = size.posterWidth,
                    isFirst = isFirst && index == 0,
                )
            }
            if (isTelevision && onLibraryClick != null) {
                item(key = "library") {
                    LibraryCard(
                        label = libraryLabel,
                        onClick = onLibraryClick,
                        aspectRatio = if (section.albums.isEmpty()) POSTER_ASPECT_RATIO else 1f,
                        modifier = Modifier.width(size.posterWidth),
                    )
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
        shape = RoundedCornerShape(6.dp),
        color = CardColor,
        modifier = modifier.aspectRatio(aspectRatio).focusHighlight(),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(label, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        }
    }
}
