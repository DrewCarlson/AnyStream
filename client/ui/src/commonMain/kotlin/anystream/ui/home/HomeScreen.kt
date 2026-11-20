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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import anystream.models.*
import anystream.presentation.home.*
import anystream.presentation.media.MediaCardModel
import anystream.ui.components.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** From this width on, there is room for larger cards. */
private val WideLayoutWidth = 600.dp

private const val CAROUSEL_SIZE = 7

@Composable
fun HomeScreen(
    model: HomeScreenModel,
    onMetadataClick: (metadataId: MetadataId) -> Unit,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    onViewLibraryClick: (libraryId: LibraryId) -> Unit,
    scrollToTopRequests: Flow<Unit>,
    modifier: Modifier = Modifier,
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
                    scrollToTopRequests = scrollToTopRequests,
                    modifier = modifier,
                )
            }

            is HomeScreenModel.LoadingFailed -> {
                StatusScreen(
                    modifier = modifier,
                    message = "Couldn't load your home screen.",
                    onRetry = currentModel.onRetry,
                )
            }

            HomeScreenModel.Empty -> {
                StatusScreen(
                    modifier = modifier,
                    message = "Your library is empty. Movies and shows will appear here once they are added.",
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
    scrollToTopRequests: Flow<Unit>,
    modifier: Modifier = Modifier,
) {
    val scrollState = rememberScrollState()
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
            val isWide = maxWidth >= WideLayoutWidth
            // On small screens and in landscape, the rows below have to be in sight.
            val carouselHeight = (maxHeight * 0.55f).coerceIn(200.dp, 375.dp)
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
                    Box(
                        modifier = Modifier
                            .height(carouselHeight)
                            .fillMaxWidth(),
                    ) {
                        MediaCarousel(pagerState = pagerState, movies = populars, onClick = onMetadataClick)
                        PagerIndicator(count = populars.size, currentPage = pagerState.currentPage)
                    }
                    CarouselAutoPlayHandler(pagerState, populars.size)
                }

                model.sections.forEach { section ->
                    key(section.title) {
                        CardSection(
                            section = section,
                            isWide = isWide,
                            onMetadataClick = onMetadataClick,
                            onPlayClick = onPlayClick,
                            onViewLibraryClick = onViewLibraryClick,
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
    isWide: Boolean,
    onMetadataClick: (metadataId: MetadataId) -> Unit,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    onViewLibraryClick: (LibraryId) -> Unit,
    onMenuClick: (MediaCardModel) -> Unit,
) {
    val library = section.library
    SectionHeader(
        title = section.title,
        ctaText = if (library?.mediaKind == MediaKind.TV) "All Shows" else "All Movies",
        onCtaClick = library?.let { { onViewLibraryClick(it.id) } },
    )
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(if (isWide) 16.dp else 12.dp),
        contentPadding = PaddingValues(horizontal = 16.dp),
    ) {
        items(section.cards, key = { it.metadataId.value }) { card ->
            if (section.isWatching) {
                WatchingCard(
                    card = card,
                    onPlayClick = onPlayClick,
                    onMenuClick = { onMenuClick(card) },
                    width = if (isWide) 280.dp else 220.dp,
                    modifier = Modifier.animateItem(),
                )
            } else {
                PosterCard(
                    title = card.title,
                    mediaId = card.metadataId,
                    onClick = { onMetadataClick(card.metadataId) },
                    onPlayClick = card.mediaLinkId?.let { { onPlayClick(it) } },
                    width = if (isWide) 150.dp else PosterCardWidth,
                    subtitle = card.subtitle,
                    state = card.state,
                    onMenuClick = { onMenuClick(card) }.takeIf { card.actions.isNotEmpty() },
                    modifier = Modifier.animateItem(),
                )
            }
        }
    }
}
