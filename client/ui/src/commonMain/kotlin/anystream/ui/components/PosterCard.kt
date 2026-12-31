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
package anystream.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.desktop.ui.tooling.preview.Preview
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserMediaState
import anystream.presentation.media.MediaCardModel
import anystream.presentation.media.description
import anystream.ui.theme.AppTheme
import anystream.ui.theme.Corners
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.focusHighlight
import anystream.ui.util.playsWithKey
import anystream.ui.util.windowSize

internal const val POSTER_ASPECT_RATIO = .664f

private val cardShape = Corners.small
internal val scrimColor = Color(0xB3000000)

/**
 * With an unspecified [width] it is as wide as [modifier] or the parent allows.
 *
 * @param isFirst whether the focus starts here on its screen.
 * @param isPlayed whether [onClick] plays it.
 * @param hasSubtitle whether its line is kept free without a [subtitle], so that all cards of a row are equally high.
 */
@Composable
internal fun PosterCard(
    title: String?,
    mediaId: MetadataId,
    onClick: (() -> Unit)?,
    onPlayClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onClickLabel: String = "Open details",
    aspectRatio: Float = POSTER_ASPECT_RATIO,
    width: Dp = windowSize.posterWidth,
    subtitle: String? = null,
    state: UserMediaState? = null,
    onMenuClick: (() -> Unit)? = null,
    isFirst: Boolean = false,
    stateDescription: String? = state?.description,
    hasSubtitle: Boolean = subtitle != null,
    isPlayed: Boolean = false,
) {
    val interactions = remember { MutableInteractionSource() }
    Column(
        modifier = modifier.width(width),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(aspectRatio)
                .then(if (onClick == null) Modifier else Modifier.focusHighlight(isFirst))
                .pressScale(interactions, cardShape)
                .playsWithKey(onPlayClick)
                .cardClickable(title, subtitle, onClick, onClickLabel, onMenuClick, stateDescription, interactions),
            contentAlignment = Alignment.Center,
        ) {
            val imageProvider = LocalImageProvider.current
            MediaImage(
                urls = remember(mediaId) { listOf(imageProvider.url("poster", mediaId, 300)) },
                title = title.orEmpty(),
                modifier = Modifier.fillMaxSize(),
            )
            if (onPlayClick != null) HoverPlayButton(title.orEmpty(), interactions, onPlayClick)
            if (isPlayed) PlayMark(Modifier.align(Alignment.BottomStart))
            WatchedOverlay(state)
        }

        if (title != null) CardCaption(title, subtitle, hasSubtitle)
    }
}

/** Reads the state of the pointer by itself, the card doesn't change with it. */
@Composable
private fun HoverPlayButton(
    title: String,
    interactions: InteractionSource,
    onClick: () -> Unit,
) {
    val isHovered by interactions.collectIsHoveredAsState()
    AnimatedVisibility(visible = isHovered, enter = fadeIn(Motion.enter()), exit = fadeOut(Motion.exit())) {
        Icon(
            imageVector = Icons.Default.PlayCircle,
            contentDescription = "Play $title",
            modifier = Modifier
                .background(MaterialTheme.colorScheme.background, CircleShape)
                .clip(CircleShape)
                .clickable(onClick = onClick)
                .padding(2.dp)
                .size(36.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
    }
}

/** Something to continue, a click plays it. */
@Composable
internal fun WatchingCard(
    card: MediaCardModel,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    onMenuClick: (() -> Unit)?,
    width: Dp,
    modifier: Modifier = Modifier,
    isFirst: Boolean = false,
) {
    val onPlay = card.mediaLinkId?.let { { onPlayClick(it) } }
    val interactions = remember { MutableInteractionSource() }
    Column(
        modifier = modifier.width(width),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .focusHighlight(isFirst)
                .pressScale(interactions, cardShape)
                .playsWithKey(onPlay)
                .cardClickable(
                    title = card.title,
                    subtitle = card.facts.joinToString().ifEmpty { null },
                    onClick = onPlay,
                    onClickLabel = if (card.state?.progress == null) "Play" else "Resume",
                    onMenuClick = onMenuClick,
                    description = card.state?.description,
                    interactions = interactions,
                ),
        ) {
            val imageProvider = LocalImageProvider.current
            MediaImage(
                urls = remember(card.metadataId, card.showId) {
                    val showId = card.showId
                    if (showId == null) {
                        listOf(
                            imageProvider.url("backdrop", card.metadataId, 640),
                            imageProvider.url("poster", card.metadataId, 300),
                        )
                    } else {
                        listOf(
                            imageProvider.url("poster", card.metadataId, 640),
                            imageProvider.url("backdrop", showId, 640),
                        )
                    }
                },
                title = "",
                modifier = Modifier.fillMaxSize(),
            )
            PlayMark(Modifier.align(Alignment.BottomStart))
            WatchedOverlay(card.state)
        }
        CardCaption(card.title, card.shortFacts, hasDetail = true)
    }
}

/** Tells that a click plays the card. */
@Composable
private fun PlayMark(modifier: Modifier = Modifier) {
    Icon(
        imageVector = Icons.Rounded.PlayArrow,
        contentDescription = null,
        tint = Color.White,
        modifier = modifier
            .padding(start = Space.xs, bottom = Space.s)
            .background(scrimColor, CircleShape)
            .padding(6.dp)
            .size(20.dp),
    )
}

internal fun Modifier.cardClickable(
    title: String?,
    subtitle: String?,
    onClick: (() -> Unit)?,
    onClickLabel: String,
    onMenuClick: (() -> Unit)?,
    description: String?,
    interactions: MutableInteractionSource,
): Modifier {
    if (onClick == null) return this
    return opensMenu(onMenuClick)
        .combinedClickable(
            interactionSource = interactions,
            indication = ripple(focusRingShape = cardShape),
            onClickLabel = onClickLabel,
            role = Role.Button,
            onLongClickLabel = MENU_LABEL.takeIf { onMenuClick != null },
            onLongClick = onMenuClick,
            onClick = onClick,
        ).semantics {
            if (title != null) contentDescription = listOfNotNull(title, subtitle).joinToString()
            description?.let { stateDescription = it }
        }
}

/** The card already tells screen readers the text. */
@Composable
private fun CardCaption(
    title: String,
    detail: String?,
    hasDetail: Boolean,
) {
    Column(Modifier.clearAndSetSemantics {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (hasDetail) {
            Text(
                text = detail.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = SecondaryLabelColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Preview
@Composable
private fun PosterCardPreview() =
    AppTheme {
        PosterCard(
            title = "Gremlins",
            mediaId = MetadataId(""),
            onClick = {},
            onPlayClick = {},
        )
    }
