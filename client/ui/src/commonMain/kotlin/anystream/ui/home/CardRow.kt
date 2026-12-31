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
package anystream.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.style.TextAlign
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.HomeRowType
import anystream.presentation.home.HomeItem
import anystream.presentation.home.HomeSection
import anystream.presentation.media.MediaCardModel
import anystream.ui.books.BookCard
import anystream.ui.components.POSTER_ASPECT_RATIO
import anystream.ui.components.PosterCard
import anystream.ui.components.SectionHeader
import anystream.ui.components.WatchingCard
import anystream.ui.media.CardColor
import anystream.ui.music.AlbumCard
import anystream.ui.theme.Corners
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.util.FocusedInPlace
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.endsRow
import anystream.ui.util.focusHighlight
import anystream.ui.util.keepsFocusInside
import anystream.ui.util.playsWithKey
import anystream.ui.util.prefersReducedMotion
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin
import anystream.ui.util.windowSize

/** Where the cards lead. */
@Immutable
internal class HomeActions(
    val onMetadataClick: (metadataId: MetadataId) -> Unit,
    val onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    val onViewLibraryClick: (LibraryId) -> Unit,
    val onAlbumClick: (metadataId: MetadataId) -> Unit,
    /** Continues it. */
    val onAudiobookClick: (bookId: MetadataId) -> Unit,
    val onAudiobookDetailsClick: (bookId: MetadataId) -> Unit,
    val onBookClick: (metadataId: MetadataId) -> Unit,
    val onMenuClick: (MediaCardModel) -> Unit,
    val onWatchlistClick: (() -> Unit)? = null,
)

/**
 * A row of cards with its title.
 *
 * @param isFirst whether the focus of the screen starts at its first card.
 * @param returns counts how often the focus has to go back there.
 */
@Composable
internal fun CardRow(
    section: HomeSection,
    widths: CardWidths,
    actions: HomeActions,
    isFirst: Boolean,
    returns: Int,
    onFocus: (MetadataId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val library = section.library
    val linkLabel = when (library?.mediaKind) {
        null -> "Open watchlist"
        MediaKind.TV -> "All shows"
        MediaKind.MUSIC -> "All music"
        MediaKind.AUDIOBOOK -> "All audiobooks"
        MediaKind.BOOK -> "All books"
        else -> "All movies"
    }
    val onLinkClick = when {
        library != null -> ({ actions.onViewLibraryClick(library.id) })
        section.rowId == HomeRowType.WATCHLIST.id -> actions.onWatchlistClick
        else -> null
    }
    val keyFocus = LocalKeyFocus.current
    // On TVs a row already moves with the focus, and its cards would move on their own when coming back to the screen.
    val isStill = prefersReducedMotion() || keyFocus.isTelevision
    val hasLinkCard = keyFocus.isTelevision && onLinkClick != null
    val listState = rememberLazyListState()
    val firstId = section.items.firstOrNull()?.id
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
    LaunchedEffect(returns) {
        if (returns == 0) return@LaunchedEffect
        // Coming from another row, this one gives the focus to the card that had it before.
        repeat(2) {
            listState.scrollToItem(0)
            withFrameNanos {}
            keyFocus.screen?.first?.requestFocus(FocusDirection.Enter)
        }
    }
    Column(modifier) {
        SectionHeader(section.title, linkLabel = linkLabel, onClick = onLinkClick)
        FocusedInPlace {
            LazyRow(
                modifier = Modifier.keepsFocusInside().focusRestorer(),
                state = listState,
                horizontalArrangement = Arrangement.spacedBy(windowSize.cardSpacing),
                contentPadding = PaddingValues(start = screenMargin, end = screenEndMargin),
            ) {
                itemsIndexed(section.items, key = { _, item -> item.id.value }, contentType = { _, item -> item::class }) { index, item ->
                    val motion = if (isStill) {
                        Modifier
                    } else {
                        Modifier.animateItem(fadeInSpec = Motion.enter(), placementSpec = Motion.enter(), fadeOutSpec = Motion.exit())
                    }
                    HomeCard(
                        item = item,
                        isWatching = section.isWatching,
                        isReading = section.rowId == HomeRowType.CONTINUE_READING.id,
                        widths = widths,
                        actions = actions,
                        isFirst = isFirst && index == 0,
                        modifier = motion.remembersFocus(item.id).endsRow(!hasLinkCard && index == section.items.lastIndex),
                    )
                }
                if (hasLinkCard) {
                    item(
                        key = "link",
                        contentType = "link",
                    ) { LinkCard(linkLabel, onLinkClick, Modifier.width(widths.poster).endsRow(true)) }
                }
            }
        }
    }
}

@Composable
private fun HomeCard(
    item: HomeItem,
    isWatching: Boolean,
    isReading: Boolean,
    widths: CardWidths,
    actions: HomeActions,
    isFirst: Boolean,
    modifier: Modifier = Modifier,
) {
    when (item) {
        is HomeItem.Title -> {
            val card = item.card
            val onMenuClick = if (card.actions.isEmpty()) null else ({ actions.onMenuClick(card) })
            if (isWatching) {
                WatchingCard(
                    card = card,
                    onPlayClick = actions.onPlayClick,
                    onMenuClick = onMenuClick,
                    width = widths.still,
                    isFirst = isFirst,
                    modifier = modifier,
                )
            } else if (isReading) {
                val onPlay = { actions.onAudiobookClick(card.metadataId) }
                PosterCard(
                    title = card.title,
                    mediaId = card.metadataId,
                    width = widths.cover,
                    aspectRatio = 1f,
                    onClick = onPlay,
                    onPlayClick = null,
                    onClickLabel = if (card.state?.progress == null) "Play" else "Resume",
                    isFirst = isFirst,
                    subtitle = card.shortFacts,
                    hasSubtitle = true,
                    state = card.state,
                    isPlayed = true,
                    modifier = modifier.playsWithKey(onPlay),
                )
            } else {
                val onOpen = if (card.isAudiobook) actions.onAudiobookDetailsClick else actions.onMetadataClick
                PosterCard(
                    title = card.title,
                    mediaId = card.metadataId,
                    width = if (card.isAudiobook) widths.cover else widths.poster,
                    aspectRatio = if (card.isAudiobook) 1f else POSTER_ASPECT_RATIO,
                    onClick = { onOpen(card.metadataId) },
                    onPlayClick = card.mediaLinkId?.let { { actions.onPlayClick(it) } },
                    isFirst = isFirst,
                    subtitle = card.subtitle,
                    hasSubtitle = true,
                    state = card.state,
                    onMenuClick = onMenuClick,
                    modifier = modifier,
                )
            }
        }

        is HomeItem.Album -> {
            AlbumCard(item.album, actions.onAlbumClick, modifier, width = widths.cover, isFirst = isFirst)
        }

        is HomeItem.Read -> {
            BookCard(item.book, actions.onBookClick, modifier, width = widths.poster, isFirst = isFirst)
        }
    }
}

/** The end of a row on TVs. */
@Composable
private fun LinkCard(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        shape = Corners.small,
        color = CardColor,
        modifier = modifier.aspectRatio(POSTER_ASPECT_RATIO).focusHighlight(),
    ) {
        Column(
            modifier = Modifier.padding(vertical = Space.s, horizontal = Space.xxs),
            verticalArrangement = Arrangement.spacedBy(Space.xs, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null)
            Text(label, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
        }
    }
}
