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

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.Book
import anystream.models.api.MusicAlbum
import anystream.presentation.media.MediaCardModel
import anystream.ui.components.MediaImage
import anystream.ui.components.PlainLogo
import anystream.ui.components.RoundIconButton
import anystream.ui.components.TitleLogo
import anystream.ui.components.WatchedProgress
import anystream.ui.components.onRightClick
import anystream.ui.components.opensMenu
import anystream.ui.theme.Corners
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.TV_MARGIN
import anystream.ui.util.WindowSize
import anystream.ui.util.focusHighlight
import anystream.ui.util.prefersReducedMotion
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin
import anystream.ui.util.windowSize
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds

/** Until the picture follows the focus, it doesn't load for cards that are only passed. */
private val PICTURE_DELAY = 200.milliseconds

private val TV_LOGO_WIDTH = 320.dp
private val TV_LOGO_HEIGHT = 96.dp

/** How much slower the picture at the top scrolls away than what is in front of it. */
private const val PICTURE_LAG = 0.35f

/**
 * The [card] at the top of the home screen, at least [minHeight] high. Its picture goes behind the status bar.
 *
 * @param scrolled in pixels, only read while drawing.
 */
@Composable
internal fun HomeHero(
    card: MediaCardModel,
    minHeight: Dp,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    onDetailsClick: (metadataId: MetadataId) -> Unit,
    modifier: Modifier = Modifier,
    onMenuClick: (() -> Unit)? = null,
    scrolled: () -> Int = { 0 },
) {
    val isCompact = windowSize == WindowSize.COMPACT
    val onDetails = { onDetailsClick(card.titleId) }
    val lag = if (prefersReducedMotion()) 0f else PICTURE_LAG
    Box(modifier.fillMaxWidth().clipToBounds()) {
        HeroPicture(
            pictures = remember(card) { card.toHero().pictures },
            hasTextBeside = !isCompact,
            modifier = Modifier
                .matchParentSize()
                .graphicsLayer { translationY = scrolled() * lag }
                // Keys and screen readers have the buttons for the same.
                .pointerInput(card.titleId, onDetailsClick, onMenuClick) {
                    detectTapGestures(
                        onLongPress = onMenuClick?.let { open -> { _: Offset -> open() } },
                        onTap = { onDetailsClick(card.titleId) },
                    )
                }.then(if (onMenuClick == null) Modifier else Modifier.onRightClick(onMenuClick)),
        )
        Column(
            modifier = Modifier
                .heightIn(min = minHeight)
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .padding(WindowInsets.statusBars.asPaddingValues())
                .padding(start = screenMargin, end = screenEndMargin, top = Space.l, bottom = Space.xs),
            verticalArrangement = Arrangement.spacedBy(Space.xs, Alignment.Bottom),
        ) {
            Column {
                if (card.hasLogo) TitleLogo(card.titleId)
                HeroTitle(card.title, Modifier.semantics { heading() }, isBelowLogo = card.hasLogo)
            }
            HeroFacts(card.shortFacts)
            card.state?.progress?.let {
                WatchedProgress(
                    progress = it,
                    modifier = Modifier
                        .padding(top = Space.xxs)
                        .widthIn(max = 200.dp)
                        .clip(Corners.full)
                        .clearAndSetSemantics {},
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(Space.s),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = Space.xs),
            ) {
                val mainButton = (if (isCompact) Modifier.weight(1f) else Modifier.widthIn(min = 160.dp)).opensMenu(onMenuClick)
                val play = card.play
                if (play == null) {
                    HeroButton("Details", Icons.Outlined.Info, onDetails, mainButton)
                } else {
                    HeroButton(play.label, Icons.Rounded.PlayArrow, onClick = { onPlayClick(play.mediaLinkId) }, mainButton)
                    RoundIconButton(Icons.Outlined.Info, "Details", onDetails)
                }
            }
        }
    }
}

@Composable
private fun HeroButton(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Button(onClick = onClick, modifier = modifier.heightIn(min = 48.dp).focusHighlight(isFirst = true)) {
        Icon(icon, contentDescription = null, modifier = Modifier.padding(end = Space.xs).size(24.dp))
        Text(label)
    }
}

@Composable
private fun HeroTitle(
    title: String,
    modifier: Modifier = Modifier,
    isBelowLogo: Boolean = false,
    maxLines: Int = 2,
) = Text(
    text = title,
    style = MaterialTheme.typography.run { if (isBelowLogo) titleLarge else headlineLarge },
    maxLines = maxLines,
    overflow = TextOverflow.Ellipsis,
    modifier = modifier,
)

@Composable
private fun HeroFacts(facts: String?) {
    if (facts.isNullOrEmpty()) return
    Text(
        text = facts,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** What the top of the home screen shows on a TV about the card with the focus. */
internal data class HeroContent(
    val title: String,
    /** In one line. */
    val facts: String?,
    /** The type and title of images, the first one that exists is used. */
    val pictures: List<Pair<String, MetadataId>> = emptyList(),
    /** The title whose name also exists as a picture. */
    val logoId: MetadataId? = null,
)

internal fun MediaCardModel.toHero() =
    HeroContent(
        title = title,
        facts = shortFacts,
        // Audiobooks only have a small cover.
        pictures = if (isAudiobook) emptyList() else listOf("backdrop" to titleId, "poster" to metadataId),
        logoId = titleId.takeIf { hasLogo },
    )

internal fun MusicAlbum.toHero() = HeroContent(title, facts(artist, year?.toString()))

internal fun Book.toHero() = HeroContent(title, facts(author, series, year?.toString()))

private fun facts(vararg facts: String?): String? = facts.filterNotNull().joinToString(" · ").ifEmpty { null }

/** @param shown read in here, so that moving the focus doesn't recompose the rows. */
@Composable
internal fun TelevisionHero(
    shown: () -> HeroContent?,
    modifier: Modifier = Modifier,
) {
    val content = shown() ?: return
    val logoId = content.logoId
    val shownLogoId by produceState(logoId, logoId) {
        if (value == logoId) return@produceState
        value = null
        delay(PICTURE_DELAY)
        value = logoId
    }
    Column(
        // The card with the focus already tells most of it.
        modifier = modifier
            .padding(start = screenMargin, top = TV_MARGIN, bottom = Space.xs)
            .clearAndSetSemantics { contentDescription = "Selected: ${content.title}" },
        verticalArrangement = Arrangement.spacedBy(Space.xs, Alignment.Bottom),
    ) {
        if (logoId == null) {
            HeroTitle(content.title)
        } else {
            // Takes what the lines below leave free.
            Box(Modifier.weight(1f, fill = false).height(TV_LOGO_HEIGHT).width(TV_LOGO_WIDTH)) {
                shownLogoId?.takeIf { it == logoId }?.let { PlainLogo(it, Modifier.fillMaxSize()) }
            }
            HeroTitle(content.title, isBelowLogo = true, maxLines = 1)
        }
        HeroFacts(content.facts)
    }
}

/** The picture behind [TelevisionHero] and the start of the rows. */
@Composable
internal fun TelevisionBackdrop(
    shown: () -> HeroContent?,
    modifier: Modifier = Modifier,
) {
    val current = shown()?.pictures.orEmpty()
    val pictures by produceState(current, current) {
        if (value == current) return@produceState
        delay(PICTURE_DELAY)
        value = current
    }
    val fade: FiniteAnimationSpec<Float> = if (prefersReducedMotion()) snap() else tween(Motion.SCREEN)
    Crossfade(pictures, modifier, animationSpec = fade) {
        HeroPicture(it, hasTextBeside = true, Modifier.fillMaxSize())
    }
}

/** Fades into the background at the bottom, and at the start when there is [hasTextBeside]. */
@Composable
private fun HeroPicture(
    pictures: List<Pair<String, MetadataId>>,
    hasTextBeside: Boolean,
    modifier: Modifier = Modifier,
) {
    val images = LocalImageProvider.current
    val background = MaterialTheme.colorScheme.background
    Box(
        modifier.drawWithCache {
            val clear = background.copy(alpha = 0f)
            val side = Brush.horizontalGradient(0f to background, 0.6f to background.copy(alpha = 0.3f), 1f to clear)
            val bottom = Brush.verticalGradient(
                // The bar of the system stays readable.
                0f to background.copy(alpha = 0.4f),
                0.16f to clear,
                0.38f to clear,
                0.7f to background.copy(alpha = 0.72f),
                1f to background,
            )
            onDrawWithContent {
                drawContent()
                if (hasTextBeside) drawRect(side)
                drawRect(bottom)
            }
        },
    ) {
        if (pictures.isNotEmpty()) {
            MediaImage(
                urls = remember(pictures) { pictures.map { (type, id) -> images.url(type, id, 1280) } },
                title = "",
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
