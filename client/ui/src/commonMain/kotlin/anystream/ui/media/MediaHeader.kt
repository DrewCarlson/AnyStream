/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.presentation.media.MediaDetailsModel
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.media.RatingModel
import anystream.presentation.media.TitlePictures
import anystream.ui.components.POSTER_ASPECT_RATIO
import anystream.ui.components.Skeleton
import anystream.ui.components.SkeletonBox
import anystream.ui.components.SkeletonRow
import anystream.ui.components.SkeletonText
import anystream.ui.components.TitleLogo
import anystream.ui.components.TitlePicture
import anystream.ui.components.logoRoom
import anystream.ui.generated.resources.Res
import anystream.ui.generated.resources.tmdb_small
import anystream.ui.theme.Corners
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.focusShape
import anystream.ui.util.hasWideDetails
import anystream.ui.util.isShortWindow
import anystream.ui.util.keepsFocus
import anystream.ui.util.prefersReducedMotion
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin
import anystream.ui.util.scrollsWithKeys
import anystream.ui.util.windowSize
import org.jetbrains.compose.resources.painterResource

/** What the header leaves free for the backdrop above it. The play button still has to be in sight. */
internal val headerTop: Dp
    @Composable get() = when {
        isShortWindow -> 64.dp
        hasWideDetails -> 200.dp
        else -> 208.dp
    }

private val headerPosterWidth: Dp
    @Composable get() = when {
        LocalKeyFocus.current.isTelevision -> 128.dp
        isShortWindow -> windowSize.posterWidth
        else -> 200.dp
    }

/** The header of a title in the library. */
@Composable
internal fun MediaHeader(
    model: MediaScreenModel.Loaded,
    isWide: Boolean,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    onTrailerClick: (url: String) -> Unit,
    share: ShareAction?,
    onShowDevices: (() -> Unit)?,
    onMetadataClick: (metadataId: MetadataId) -> Unit,
    onRequestsClick: () -> Unit,
    onPlayWhenReady: () -> Unit,
    scrollOffset: () -> Int = { 0 },
) {
    val details = model.details
    val file = details.files.find { it.id == model.play?.mediaLinkId }
    val images = LocalImageProvider.current
    var isRating by rememberSaveable { mutableStateOf(false) }
    // The poster of an episode is a still image, the one of its show fits here.
    val posterId = details.showId?.takeIf { details.mediaType == MediaType.TV_EPISODE } ?: details.mediaId
    TitleHeader(
        details = details,
        backdropUrl = images.url("backdrop", details.showId ?: details.mediaId, 1280),
        posterUrl = images.url("poster", posterId, 300),
        earlierPictures = model.earlierPictures,
        isWide = isWide,
        onMetadataClick = onMetadataClick,
        badges = file?.badges.orEmpty(),
        personalRating = model.personalRating?.value,
        onRatingClick = { isRating = true }.takeIf { model.personalRating != null },
        scrollOffset = scrollOffset,
    ) { MediaActions(model, isWide, onPlayClick, onTrailerClick, share, onShowDevices, onRequestsClick, onPlayWhenReady) }
    model.personalRating?.takeIf { isRating }?.let { RatingSheet(details.name, it, model.onRate, onDismiss = { isRating = false }) }
}

/**
 * The title and the actions in front of the backdrop. Wide windows also have room for the poster and the summary.
 *
 * @param scrollOffset how far the page has moved, which the backdrop follows more slowly.
 */
@Composable
internal fun TitleHeader(
    details: MediaDetailsModel,
    backdropUrl: String?,
    posterUrl: String?,
    isWide: Boolean,
    onMetadataClick: (metadataId: MetadataId) -> Unit,
    earlierPictures: TitlePictures? = null,
    badges: List<String> = emptyList(),
    personalRating: Int? = null,
    onRatingClick: (() -> Unit)? = null,
    scrollOffset: () -> Int = { 0 },
    actions: @Composable () -> Unit,
) {
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        // The back button would be in its way in short windows that aren't wide.
        val hasLogo = details.hasLogo && (isWide || !isShortWindow)
        // It's in front of the backdrop, so that a page with a logo isn't longer than others. Short windows show little of it.
        val logoTop = if (hasLogo && !isShortWindow) logoRoom else 0.dp
        val top = if (hasLogo && LocalKeyFocus.current.isTelevision && isShortWindow) Space.xl else headerTop
        Backdrop(backdropUrl, earlierPictures?.wideUrl(isWide), isWide, scrollOffset)
        Row(
            modifier = Modifier
                .contentWidth()
                .padding(WindowInsets.statusBars.asPaddingValues())
                .padding(start = screenMargin, top = top - logoTop, end = screenEndMargin),
            horizontalArrangement = Arrangement.spacedBy(Space.l),
        ) {
            if (isWide) {
                TitlePicture(
                    url = posterUrl,
                    earlierUrl = earlierPictures?.posterUrl,
                    modifier = Modifier
                        .padding(top = logoTop)
                        .width(headerPosterWidth)
                        .aspectRatio(POSTER_ASPECT_RATIO)
                        .clip(Corners.small)
                        .background(CardColor),
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.m)) {
                MediaMetadata(details, hasLogo, badges, personalRating, onRatingClick, isWide, onMetadataClick)
                val hasSummary = isWide && details.hasSummary
                // It would move the play button out of sight on phones.
                val isSummaryLast = isShortWindow && !LocalKeyFocus.current.isTelevision
                if (hasSummary && !isSummaryLast) MediaSummary(details)
                actions()
                if (hasSummary && isSummaryLast) MediaSummary(details)
            }
        }
    }
}

@Composable
private fun Backdrop(
    url: String?,
    earlierUrl: String?,
    isWide: Boolean,
    scrollOffset: () -> Int,
) {
    val background = MaterialTheme.colorScheme.background
    val hasMotion = !prefersReducedMotion() && !LocalKeyFocus.current.isTelevision
    // In short windows the text starts close to the top.
    val topAlpha = if (isShortWindow) 0.6f else 0.2f
    val height = if (isWide && !isShortWindow) 480.dp else 340.dp
    Box(
        Modifier
            .fillMaxWidth()
            .height(height)
            .then(if (hasMotion) Modifier.graphicsLayer { translationY = scrollOffset() * BACKDROP_LAG } else Modifier),
    ) {
        TitlePicture(url, earlierUrl, Modifier.fillMaxSize(), fadeMillis = Motion.SCREEN, alignment = Alignment.TopCenter)
        Spacer(
            Modifier.fillMaxSize().drawWithCache {
                val fromBottom = Brush.verticalGradient(
                    0f to background.copy(alpha = topAlpha),
                    0.4f to background.copy(alpha = topAlpha),
                    0.7f to background.copy(alpha = 0.8f),
                    1f to background,
                )
                val fromStart = Brush.horizontalGradient(
                    0f to background.copy(alpha = 0.9f),
                    0.5f to background.copy(alpha = 0.6f),
                    1f to background.copy(alpha = 0f),
                )
                onDrawBehind {
                    drawRect(fromBottom)
                    if (isWide) drawRect(fromStart)
                }
            },
        )
    }
}

/** For the backdrop. Phones have no room for the poster. */
internal fun TitlePictures.wideUrl(isWide: Boolean): String? = backdropUrl ?: posterUrl.takeUnless { isWide }

/** How much of the scrolling the backdrop stays behind. */
private const val BACKDROP_LAG = 0.3f

@Composable
private fun MediaMetadata(
    details: MediaDetailsModel,
    hasLogo: Boolean,
    badges: List<String>,
    personalRating: Int?,
    onRatingClick: (() -> Unit)?,
    isWide: Boolean,
    onMetadataClick: (metadataId: MetadataId) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
        details.showId?.let { showId -> Parents(details, showId, onMetadataClick) }
        Column {
            if (hasLogo) TitleLogo(details.mediaId)
            Text(
                text = details.name,
                style = MaterialTheme.typography.run {
                    when {
                        hasLogo -> headlineSmall
                        isWide -> headlineLarge
                        else -> headlineMedium
                    }
                },
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
        }
        details.upcoming?.let { Upcoming(it) }
        listOf(details.facts, details.genres).filter { it.isNotEmpty() }.forEach { facts ->
            Text(
                text = facts.joinToString(" · "),
                color = SecondaryTextColor,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        UserRatings(details.averageRating, personalRating, Modifier.padding(top = Space.xxs), onRatingClick)
        val ratings = details.ratings
        if (ratings.isNotEmpty() || badges.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Space.m),
                verticalArrangement = Arrangement.spacedBy(Space.xxs),
                itemVerticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = Space.xxs),
            ) {
                ratings.forEach { Rating(it) }
                if (badges.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) { badges.forEach { FileBadge(it) } }
                }
            }
        }
    }
}

/** When it can be seen, which matters more than anything else before that. */
@Composable
private fun Upcoming(text: String) =
    Row(horizontalArrangement = Arrangement.spacedBy(Space.xs), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.Event, contentDescription = null, Modifier.size(20.dp))
        Text(text, style = MaterialTheme.typography.titleMedium)
    }

/** Where a season or episode belongs, like "Show · Season 1 · Episode 5". */
@Composable
private fun Parents(
    details: MediaDetailsModel,
    showId: MetadataId,
    onMetadataClick: (metadataId: MetadataId) -> Unit,
) {
    val episodeLabel = details.episodeLabel
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
        ParentLink(details.title, onClick = { onMetadataClick(showId) })
        // A season is the title itself.
        details.seasonTitle?.takeIf { episodeLabel != null }?.let { seasonTitle ->
            Separator()
            ParentLink(seasonTitle, onClick = { onMetadataClick(details.seasonId ?: showId) })
        }
        if (episodeLabel != null && episodeLabel != details.name) {
            Separator()
            Text(episodeLabel, style = MaterialTheme.typography.titleLarge, color = SecondaryTextColor)
        }
    }
}

@Composable
private fun ParentLink(
    text: String,
    onClick: () -> Unit,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleLarge,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .focusShape(Corners.small)
            .keepsFocus()
            .clickable(onClickLabel = "Open details", role = Role.Button, onClick = onClick),
    )
}

@Composable
private fun Separator() {
    Text("·", Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.titleLarge, color = SecondaryTextColor)
}

/** Tells something about the file, like "4K". */
@Composable
private fun FileBadge(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.background(CardColor, Corners.small).padding(horizontal = Space.xs, vertical = 2.dp),
    )
}

@Composable
private fun Rating(rating: RatingModel) {
    Row(
        modifier = Modifier.semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(Space.xxs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (rating.isTmdb) {
            Image(
                painter = painterResource(Res.drawable.tmdb_small),
                contentDescription = "TMDB rating",
                modifier = Modifier.height(12.dp),
            )
        } else {
            Text(text = rating.source, color = SecondaryTextColor, style = MaterialTheme.typography.bodyMedium)
        }
        Text(text = rating.value, style = MaterialTheme.typography.titleSmall)
    }
}

internal val MediaDetailsModel.hasSummary: Boolean
    get() = tagline != null || overview.isNotBlank() || credits.isNotEmpty()

/**
 * The overview and the most important credits.
 *
 * @param isShort for only the overview, when something that is needed more often is below.
 */
@Composable
internal fun MediaSummary(
    details: MediaDetailsModel,
    modifier: Modifier = Modifier,
    isShort: Boolean = false,
) {
    if (isShort) {
        if (details.overview.isNotBlank()) Box(modifier) { ExpandableText(details.overview) }
        return
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        details.tagline?.let { tagline ->
            Text(
                text = tagline,
                color = SecondaryTextColor,
                style = MaterialTheme.typography.bodyLarge.copy(fontStyle = FontStyle.Italic),
            )
        }
        if (details.overview.isNotBlank()) ExpandableText(details.overview)
        details.credits.forEach { credit ->
            Text(
                text = credit,
                color = SecondaryTextColor,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Three lines of [text], and the rest on demand.
 *
 * @param isAlwaysReachable whether a remote control also stops at a short text, because it couldn't scroll to it otherwise.
 */
@Composable
internal fun ExpandableText(
    text: String,
    modifier: Modifier = Modifier,
    isAlwaysReachable: Boolean = false,
) {
    var isExpanded by rememberSaveable(text) { mutableStateOf(false) }
    var isCutOff by remember(text) { mutableStateOf(false) }
    val hasMore = isCutOff || isExpanded
    val label = if (isExpanded) "Show less" else "Show more"
    val toggle = if (hasMore) {
        Modifier
            .focusShape(Corners.small)
            .keepsFocus()
            .clickable(onClickLabel = label, role = Role.Button) { isExpanded = !isExpanded }
    } else if (isAlwaysReachable) {
        Modifier.scrollsWithKeys()
    } else {
        Modifier
    }
    Column(modifier.widthIn(max = 800.dp).then(toggle)) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = if (isExpanded) Int.MAX_VALUE else 3,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!isExpanded) isCutOff = it.hasVisualOverflow },
        )
        if (hasMore) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = SecondaryTextColor,
                // The click already has this name.
                modifier = Modifier.padding(vertical = Space.xxs).clearAndSetSemantics {},
            )
        }
    }
}

/** The shape of a title while it is loading. */
@Composable
internal fun MediaSkeleton(modifier: Modifier = Modifier) {
    val isWide = hasWideDetails
    Skeleton(modifier.fillMaxSize()) {
        Column(verticalArrangement = Arrangement.spacedBy(Space.l)) {
            Row(
                modifier = Modifier
                    .padding(WindowInsets.statusBars.asPaddingValues())
                    .padding(start = screenMargin, top = headerTop, end = screenEndMargin),
                horizontalArrangement = Arrangement.spacedBy(Space.l),
            ) {
                if (isWide) {
                    val width = headerPosterWidth
                    SkeletonBox(Modifier.width(width).height(width / POSTER_ASPECT_RATIO))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.m)) {
                    SkeletonBox(Modifier.width(240.dp).height(32.dp))
                    SkeletonBox(Modifier.width(160.dp).height(16.dp))
                    if (isWide) SkeletonText(Modifier.widthIn(max = 800.dp))
                    SkeletonBox((if (isWide) Modifier.width(220.dp) else Modifier.fillMaxWidth()).height(48.dp), Corners.full)
                    if (!isWide) SkeletonText()
                }
            }
            SkeletonRow()
        }
    }
}
