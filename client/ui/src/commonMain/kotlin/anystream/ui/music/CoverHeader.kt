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
package anystream.ui.music

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.presentation.downloads.AudioDownloadModel
import anystream.presentation.music.MusicState
import anystream.ui.components.MediaImage
import anystream.ui.components.MenuAction
import anystream.ui.components.RoundIconButton
import anystream.ui.components.Skeleton
import anystream.ui.components.SkeletonBox
import anystream.ui.downloads.AudioDownloadState
import anystream.ui.downloads.menuAction
import anystream.ui.media.TitleBar
import anystream.ui.media.contentWidth
import anystream.ui.media.fadesIn
import anystream.ui.media.icon
import anystream.ui.media.isScrolledPast
import anystream.ui.media.titleBarHeight
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.WindowSize
import anystream.ui.util.focusHighlight
import anystream.ui.util.isShortWindow
import anystream.ui.util.keepsFocus
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin
import anystream.ui.util.scrollsToEnds
import anystream.ui.util.windowSize

/**
 * The top of the page of an album or a book. On phones everything is centered below a large cover, otherwise it is next to it.
 *
 * @param coverRatio the width of the cover compared to its height.
 * @param isRound for a person or band instead of something they made.
 * @param hasMargins false where the list around it has them.
 * @param details what is below the title, its texts have to use the alignment.
 */
@Composable
internal fun CoverHeader(
    coverId: MetadataId?,
    title: String,
    modifier: Modifier = Modifier,
    coverRatio: Float = 1f,
    emptyIcon: ImageVector? = null,
    isRound: Boolean = false,
    hasMargins: Boolean = true,
    details: @Composable ColumnScope.(TextAlign) -> Unit,
) {
    val shape = if (isRound) Corners.full else Corners.small
    val images = LocalImageProvider.current
    HeaderLayout(
        coverRatio = coverRatio,
        height = if (isRound) roundCoverHeight else coverHeight,
        hasMargins = hasMargins,
        modifier = modifier,
        cover = { size ->
            if (coverId == null && emptyIcon != null) {
                EmptyCover(emptyIcon, size.clip(shape))
            } else {
                MediaImage(
                    urls = remember(coverId) { listOfNotNull(coverId?.let { images.url("poster", it, 600) }) },
                    title = "",
                    modifier = size.clip(shape),
                )
            }
        },
    ) { textAlign ->
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            textAlign = textAlign,
            modifier = Modifier.semantics { heading() },
        )
        details(textAlign)
    }
}

private val coverHeight: Dp
    @Composable get() = when {
        LocalKeyFocus.current.isTelevision -> 160.dp
        isShortWindow -> 200.dp
        windowSize == WindowSize.COMPACT -> 240.dp
        else -> 280.dp
    }

internal val roundCoverHeight: Dp
    @Composable get() = if (isShortWindow) 120.dp else 160.dp

/** How far a page with a [CoverHeader] moves until its title is hidden. */
internal val coverTitleOffset: Dp
    @Composable get() = if (windowSize == WindowSize.COMPACT && !isShortWindow) coverHeight + Space.xxl else coverHeight / 2

@Composable
internal fun EmptyCover(
    icon: ImageVector,
    modifier: Modifier = Modifier,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.clip(Corners.small).background(MaterialTheme.colorScheme.surfaceContainerHighest),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxSize(0.3f),
        )
    }
}

/** The place of the picture and the text of a [CoverHeader], for other pictures. Nothing in it has to be kept when the window changes. */
@Suppress("ktlint:compose:content-slot-reused")
@Composable
internal fun HeaderLayout(
    coverRatio: Float,
    height: Dp,
    cover: @Composable (size: Modifier) -> Unit,
    modifier: Modifier = Modifier,
    hasMargins: Boolean = true,
    details: @Composable ColumnScope.(TextAlign) -> Unit,
) {
    val isShort = isShortWindow
    val size = Modifier.size(height * coverRatio, height)
    val outside = modifier
        .fillMaxWidth()
        .then(if (hasMargins) Modifier.padding(start = screenMargin, end = screenEndMargin) else Modifier)
        .padding(top = Space.xs, bottom = Space.m)
    if (windowSize == WindowSize.COMPACT && !isShort) {
        Column(outside, Arrangement.spacedBy(Space.l), Alignment.CenterHorizontally) {
            cover(size)
            Column(verticalArrangement = Arrangement.spacedBy(Space.xxs), horizontalAlignment = Alignment.CenterHorizontally) {
                details(TextAlign.Center)
            }
        }
    } else {
        Row(outside, Arrangement.spacedBy(Space.l), Alignment.CenterVertically) {
            cover(size)
            Column(Modifier.weight(1f), Arrangement.spacedBy(Space.xxs)) { details(TextAlign.Start) }
        }
    }
}

/** Opens the page of who made something, or of the series it belongs to. */
@Composable
internal fun HeaderLink(
    text: String,
    onClick: () -> Unit,
    isEnabled: Boolean = true,
) {
    TextButton(
        onClick = onClick,
        enabled = isEnabled,
        colors = ButtonDefaults.textButtonColors(
            contentColor = MaterialTheme.colorScheme.onSurface,
            disabledContentColor = MaterialTheme.colorScheme.onSurface,
        ),
        contentPadding = PaddingValues(horizontal = Space.xxs),
        modifier = Modifier.keepsFocus(),
    ) { Text(text, style = MaterialTheme.typography.titleLarge) }
}

/** The main action of the page, where the focus starts. */
@Composable
internal fun HeaderButton(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    isEnabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        enabled = isEnabled,
        contentPadding = PaddingValues(horizontal = Space.l),
        modifier = Modifier.focusHighlight(isFirst = true).heightIn(min = 48.dp),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp))
        Text(label, Modifier.padding(start = Space.xs))
    }
}

/** The [content] of a page with a [CoverHeader] at the top, whose title moves to the bar when it scrolls away. */
@Composable
internal fun <T> CoverPage(
    state: MusicState<T>,
    name: String,
    title: (T) -> String,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    coverRatio: Float = 1f,
    content: LazyListScope.(T) -> Unit,
) {
    val loaded = state as? MusicState.Loaded
    val hadSkeleton = remember { loaded == null }
    val listState = rememberLazyListState()
    val list = remember { FocusRequester() }
    Box(modifier.fillMaxSize()) {
        MusicDetails(
            state = state,
            name = name,
            onBackClick = onBackClick,
            header = { if (loaded == null) Spacer(Modifier.height(titleBarHeight)) },
            loading = { CoverPageSkeleton(coverRatio) },
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .contentWidth()
                    .fadesIn(hadSkeleton)
                    .focusRequester(list)
                    .scrollsToEnds(listState),
                contentPadding = PaddingValues(top = titleBarHeight, bottom = Space.l + navigationBarHeight()),
            ) { content(it) }
        }
        TitleBar(
            title = loaded?.let { title(it.content) }.orEmpty(),
            isCollapsed = listState.isScrolledPast(coverTitleOffset),
            content = list.takeIf { loaded != null },
            onBackClick = onBackClick,
        )
    }
}

/** One of the few buttons next to the [HeaderButton]. TVs have the download in the menu. */
@Composable
internal fun HeaderDownload(download: AudioDownloadModel?) {
    val action = download?.action ?: return
    if (LocalKeyFocus.current.isTelevision) return
    RoundIconButton(action.icon, action.label, action.onClick, isFilled = false)
}

/** How far the download is, below the buttons. Nothing is left to tell once the button shows that it is complete. */
@Composable
internal fun HeaderDownloadState(download: AudioDownloadModel?) {
    val isComplete = download?.action?.isComplete == true
    if (!isComplete || LocalKeyFocus.current.isTelevision) AudioDownloadState(download)
}

/** What the menu of the page needs because it isn't a button. */
@Composable
internal fun AudioDownloadModel?.headerMenuAction(): MenuAction? = this?.takeIf { LocalKeyFocus.current.isTelevision }?.menuAction()

/** Has the shape of a page with a [CoverHeader] and a list below it. */
@Composable
internal fun CoverPageSkeleton(coverRatio: Float) {
    Skeleton(Modifier.contentWidth().fillMaxSize()) {
        Column {
            HeaderLayout(coverRatio, coverHeight, cover = { SkeletonBox(it) }) {
                SkeletonBox(Modifier.width(220.dp).height(28.dp))
                SkeletonBox(Modifier.padding(vertical = Space.xs).width(140.dp).height(14.dp))
                SkeletonBox(Modifier.width(120.dp).height(48.dp), Corners.full)
            }
            repeat(SKELETON_ROWS) {
                SkeletonBox(Modifier.fillMaxWidth().padding(horizontal = screenMargin, vertical = Space.s).height(20.dp))
            }
        }
    }
}

private const val SKELETON_ROWS = 6
