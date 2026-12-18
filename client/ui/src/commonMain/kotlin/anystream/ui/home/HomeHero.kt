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
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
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
import anystream.ui.components.RoundIconButton
import anystream.ui.components.WatchedProgress
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.TV_MARGIN
import anystream.ui.util.WindowSize
import anystream.ui.util.focusHighlight
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin
import anystream.ui.util.windowSize
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds

/** Until the picture follows the focus, it doesn't load for cards that are only passed. */
private val PICTURE_DELAY = 300.milliseconds

/** The [card] at the top of the home screen, at least [minHeight] high. Its picture goes behind the status bar. */
@Composable
internal fun HomeHero(
    card: MediaCardModel,
    minHeight: Dp,
    onPlayClick: (mediaLinkId: MediaLinkId) -> Unit,
    onDetailsClick: (metadataId: MetadataId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isCompact = windowSize == WindowSize.COMPACT
    Box(modifier.fillMaxWidth()) {
        HeroPicture(remember(card) { card.toHero().pictures }, hasTextBeside = !isCompact, Modifier.matchParentSize())
        Column(
            modifier = Modifier
                .heightIn(min = minHeight)
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .padding(WindowInsets.statusBars.asPaddingValues())
                .padding(start = screenMargin, end = screenEndMargin, top = Space.l, bottom = Space.xs),
            verticalArrangement = Arrangement.spacedBy(Space.s, Alignment.Bottom),
        ) {
            HeroTitle(card)
            HeroFacts(card.facts)
            card.state?.progress?.let {
                WatchedProgress(it, Modifier.widthIn(max = 240.dp).clip(Corners.full).clearAndSetSemantics {})
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
                val mainButton = if (isCompact) Modifier.weight(1f) else Modifier.widthIn(min = 160.dp)
                val play = card.play
                if (play == null) {
                    HeroButton("Details", Icons.Outlined.Info, onClick = { onDetailsClick(card.titleId) }, mainButton)
                } else {
                    HeroButton(play.label, Icons.Rounded.PlayArrow, onClick = { onPlayClick(play.mediaLinkId) }, mainButton)
                    RoundIconButton(Icons.Outlined.Info, "Details", onClick = { onDetailsClick(card.titleId) })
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

/** The logo of the title or show, or else its name. */
@Composable
private fun HeroTitle(card: MediaCardModel) {
    val logo = LocalImageProvider.current.url("logo", card.titleId, 640)
    var hasLogo by remember(logo) { mutableStateOf(true) }
    val modifier = Modifier.semantics { heading() }
    if (hasLogo) {
        AsyncImage(
            model = logo,
            contentDescription = card.title,
            alignment = Alignment.BottomStart,
            contentScale = ContentScale.Fit,
            onError = { hasLogo = false },
            modifier = modifier.fillMaxWidth(0.7f).height(72.dp),
        )
    } else {
        HeroTitle(card.title, modifier)
    }
}

@Composable
private fun HeroTitle(
    title: String,
    modifier: Modifier = Modifier,
) = Text(
    text = title,
    style = MaterialTheme.typography.headlineLarge,
    maxLines = 2,
    overflow = TextOverflow.Ellipsis,
    modifier = modifier,
)

@Composable
private fun HeroFacts(facts: List<String>) {
    if (facts.isEmpty()) return
    Text(
        text = facts.joinToString(" · "),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

/** What the top of the home screen shows on a TV about the card with the focus. */
internal data class HeroContent(
    val title: String,
    val facts: List<String>,
    /** The type and title of images, the first one that exists is used. */
    val pictures: List<Pair<String, MetadataId>> = emptyList(),
)

internal fun MediaCardModel.toHero() =
    HeroContent(
        title = title,
        facts = facts,
        // Audiobooks only have a small cover.
        pictures = if (isAudiobook) emptyList() else listOf("backdrop" to titleId, "poster" to metadataId),
    )

internal fun MusicAlbum.toHero() = HeroContent(title, listOfNotNull(artist, year?.toString()))

internal fun Book.toHero() = HeroContent(title, listOfNotNull(author, series, year?.toString()))

/** Always the name instead of a logo, which would appear too late while the focus moves. */
@Composable
internal fun TelevisionHero(
    content: HeroContent,
    modifier: Modifier = Modifier,
) {
    Column(
        // The card with the focus already tells most of it.
        modifier = modifier
            .padding(start = screenMargin, top = TV_MARGIN, bottom = Space.xs)
            .clearAndSetSemantics { contentDescription = "Selected: ${content.title}" },
        verticalArrangement = Arrangement.spacedBy(Space.xs, Alignment.Bottom),
    ) {
        HeroTitle(content.title)
        HeroFacts(content.facts)
    }
}

/** The picture behind [TelevisionHero] and the start of the rows. */
@Composable
internal fun TelevisionBackdrop(
    content: HeroContent,
    modifier: Modifier = Modifier,
) {
    val pictures by produceState(content.pictures, content.pictures) {
        if (value == content.pictures) return@produceState
        delay(PICTURE_DELAY)
        value = content.pictures
    }
    Crossfade(pictures, modifier, animationSpec = tween(durationMillis = 250)) {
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
    if (pictures.isEmpty()) return
    val images = LocalImageProvider.current
    val background = MaterialTheme.colorScheme.background
    val clear = background.copy(alpha = 0f)
    Box(modifier) {
        MediaImage(
            urls = remember(pictures) { pictures.map { (type, id) -> images.url(type, id, 1280) } },
            title = "",
            modifier = Modifier.fillMaxSize(),
        )
        if (hasTextBeside) {
            Spacer(
                Modifier
                    .fillMaxSize()
                    .background(Brush.horizontalGradient(0f to background, 0.6f to background.copy(alpha = 0.3f), 1f to clear)),
            )
        }
        Spacer(
            Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(0.3f to clear, 0.7f to background.copy(alpha = 0.7f), 1f to background)),
        )
    }
}
