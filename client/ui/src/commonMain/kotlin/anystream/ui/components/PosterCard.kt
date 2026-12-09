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
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.desktop.ui.tooling.preview.Preview
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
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
import anystream.models.asFriendlyString
import anystream.presentation.media.MediaCardModel
import anystream.presentation.media.description
import anystream.ui.theme.AppTheme
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.focusHighlight
import anystream.ui.util.playsWithKey
import anystream.ui.util.windowSize

internal const val POSTER_ASPECT_RATIO = .664f

private val cardShape = RoundedCornerShape(6.dp)
internal val scrimColor = Color(0xB3000000)

/**
 * With an unspecified [width] it is as wide as [modifier] or the parent allows.
 *
 * @param isFirst whether the focus starts here on its screen.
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
) {
    val hovers = remember { MutableInteractionSource() }
    val isHovered by hovers.collectIsHoveredAsState()

    Column(
        modifier = modifier.width(width),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(aspectRatio)
                .then(if (onClick == null) Modifier else Modifier.focusHighlight(isFirst))
                .shadow(elevation = 8.dp, cardShape)
                .clip(cardShape)
                .playsWithKey(onPlayClick)
                .cardClickable(title, subtitle, state, onClick, onClickLabel, onMenuClick, stateDescription)
                .hoverable(hovers),
            contentAlignment = Alignment.Center,
        ) {
            val imageProvider = LocalImageProvider.current
            MediaImage(
                urls = remember(mediaId) { listOf(imageProvider.url("poster", mediaId, 300)) },
                title = title.orEmpty(),
                modifier = Modifier.fillMaxSize(),
            )
            if (onPlayClick != null) {
                androidx.compose.animation.AnimatedVisibility(
                    visible = isHovered,
                    enter = fadeIn(tween(400)),
                    exit = fadeOut(tween(400)),
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayCircle,
                        contentDescription = "Play ${title.orEmpty()}",
                        modifier = Modifier
                            .background(MaterialTheme.colorScheme.background, CircleShape)
                            .clip(CircleShape)
                            .clickable(onClick = onPlayClick)
                            .padding(2.dp)
                            .size(36.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            WatchedOverlay(state)
        }

        if (title != null) {
            CardCaption(title, listOfNotNull(subtitle), onMenuClick)
        }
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
    onAudiobookClick: (bookId: MetadataId) -> Unit = {},
) {
    val onPlay = if (card.isAudiobook) {
        { onAudiobookClick(card.metadataId) }
    } else {
        card.mediaLinkId?.let { { onPlayClick(it) } }
    }
    val remaining = card.remaining
        ?.asFriendlyString()
        ?.takeIf(String::isNotBlank)
        ?.let { "$it left" }
    Column(
        modifier = modifier.width(width),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .focusHighlight(isFirst)
                .shadow(elevation = 8.dp, cardShape)
                .clip(cardShape)
                .playsWithKey(onPlay)
                .cardClickable(
                    title = card.title,
                    subtitle = listOfNotNull(card.subtitle, remaining).joinToString().ifEmpty { null },
                    state = card.state,
                    onClick = onPlay,
                    onClickLabel = if (card.state?.progress == null) "Play" else "Resume",
                    onMenuClick = onMenuClick,
                ),
            contentAlignment = Alignment.Center,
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
            Icon(
                imageVector = Icons.Default.PlayArrow,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier
                    .background(scrimColor, CircleShape)
                    .padding(8.dp)
                    .size(24.dp),
            )
            WatchedOverlay(card.state)
        }
        CardCaption(card.title, listOfNotNull(card.subtitle, remaining), onMenuClick)
    }
}

private fun Modifier.cardClickable(
    title: String?,
    subtitle: String?,
    state: UserMediaState?,
    onClick: (() -> Unit)?,
    onClickLabel: String,
    onMenuClick: (() -> Unit)?,
    description: String? = state?.description,
): Modifier {
    if (onClick == null) return this
    val secondaryClick = if (onMenuClick == null) {
        Modifier
    } else {
        Modifier.pointerInput(onMenuClick) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) onMenuClick()
                }
            }
        }
    }
    return combinedClickable(
        interactionSource = null,
        indication = ripple(focusRingShape = cardShape),
        onClickLabel = onClickLabel,
        role = Role.Button,
        onLongClickLabel = "More options".takeIf { onMenuClick != null },
        onLongClick = onMenuClick,
        onClick = onClick,
    ).then(secondaryClick).semantics {
        if (title != null) contentDescription = listOfNotNull(title, subtitle).joinToString()
        description?.let { stateDescription = it }
    }
}

/** The card already tells screen readers the text. */
@Composable
private fun CardCaption(
    title: String,
    details: List<String>,
    onMenuClick: (() -> Unit)?,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clearAndSetSemantics {},
        )
        Row {
            Column(
                modifier = Modifier.weight(1f).clearAndSetSemantics {},
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                details.forEach { detail ->
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = SecondaryLabelColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (onMenuClick != null) MenuButton(title, onMenuClick)
        }
    }
}

/** Not on TVs, where holding OK opens the menu and every button is another stop for the remote control. */
@Composable
internal fun MenuButton(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (LocalKeyFocus.current.isTelevision) return
    Icon(
        imageVector = Icons.Default.MoreVert,
        contentDescription = "More options for $title",
        tint = SecondaryLabelColor,
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 2.dp)
            .size(20.dp),
    )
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
