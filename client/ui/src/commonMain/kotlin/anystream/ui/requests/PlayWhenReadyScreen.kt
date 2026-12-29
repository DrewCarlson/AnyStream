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
package anystream.ui.requests

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.HourglassEmpty
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.presentation.requests.PlayWhenReadyModel
import anystream.presentation.requests.TitleProgress
import anystream.presentation.requests.TitleStep
import anystream.ui.components.BackButton
import anystream.ui.components.TitlePicture
import anystream.ui.theme.Corners
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.focusHighlight
import anystream.ui.util.hasWideDetails
import anystream.ui.util.prefersReducedMotion

/** What a title is waiting for, with a bar while something goes on. */
@Composable
internal fun TitleProgressPanel(
    progress: TitleProgress,
    modifier: Modifier = Modifier,
    isLarge: Boolean = false,
) {
    val type = MaterialTheme.typography
    val labelStyle = if (isLarge) type.titleLarge else type.titleMedium
    val textStyle = if (isLarge) type.bodyLarge else type.bodyMedium
    val lines = listOfNotNull(progress.facts, progress.note)
    val description = (listOfNotNull(progress.label, progress.percent) + lines).joinToString(" · ")
    Column(
        modifier = modifier
            .widthIn(max = if (isLarge) 560.dp else 480.dp)
            .fillMaxWidth()
            .clearAndSetSemantics { contentDescription = description },
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.xs), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = progress.step.icon,
                contentDescription = null,
                modifier = Modifier.size(if (isLarge) 24.dp else 20.dp),
                tint = if (progress.isBusy) colors.primary else colors.onSurfaceVariant,
            )
            Text(progress.label, Modifier.weight(1f), style = labelStyle)
            progress.percent?.let { Text(it, style = labelStyle) }
        }
        if (progress.isBusy || progress.fraction != null) ProgressBar(progress.fraction)
        lines.forEach { Text(it, style = textStyle, color = colors.onSurfaceVariant) }
    }
}

private val TitleStep.icon: ImageVector
    get() = when (this) {
        TitleStep.WAITING -> Icons.Rounded.HourglassEmpty
        TitleStep.SEARCHING -> Icons.Rounded.Search
        TitleStep.DOWNLOADING -> Icons.Rounded.CloudDownload
        TitleStep.IMPORTING -> Icons.Rounded.VideoLibrary
        TitleStep.PROBLEM -> Icons.Rounded.ErrorOutline
    }

@Composable
private fun ProgressBar(fraction: Float?) {
    val modifier = Modifier.fillMaxWidth().height(6.dp).clip(Corners.full)
    val track = colors.surfaceContainerHighest
    if (fraction == null && !prefersReducedMotion()) {
        LinearProgressIndicator(modifier, color = colors.primary, trackColor = track)
    } else {
        // The server tells it every few seconds.
        val shown by animateFloatAsState(fraction ?: 0f, Motion.enter(Motion.SCREEN))
        LinearProgressIndicator({ shown }, modifier, color = colors.primary, trackColor = track, drawStopIndicator = {})
    }
}

/** Fills the screen until the title plays by itself. */
@Composable
internal fun PlayWhenReadyScreen(
    model: PlayWhenReadyModel,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isTelevision = LocalKeyFocus.current.isTelevision
    Box(modifier.fillMaxSize().background(colors.background).keepScreenOn()) {
        WaitingBackdrop(model)
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .safeDrawingPadding()
                .padding(horizontal = if (hasWideDetails) Space.xxl else Space.m, vertical = Space.xl),
            verticalArrangement = Arrangement.spacedBy(Space.m),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
                Text(
                    text = model.title,
                    style = MaterialTheme.typography.run { if (hasWideDetails) displaySmall else headlineMedium },
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                model.episode?.let {
                    Text(it, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            val progress = model.progress
            if (progress == null) {
                CircularProgressIndicator(Modifier.size(24.dp).semantics { contentDescription = "Loading" })
            } else {
                TitleProgressPanel(progress, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, isLarge = true)
                if (progress.step != TitleStep.PROBLEM) {
                    Text(
                        text = "Starts playing when it's ready",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            // The button for another episode appears later and doesn't move the one with the focus.
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Space.m),
                verticalArrangement = Arrangement.spacedBy(Space.xs),
            ) {
                if (isTelevision) {
                    OutlinedButton(onBackClick, Modifier.heightIn(min = 48.dp).focusHighlight(isFirst = true)) { Text("Back") }
                }
                model.ready?.let { ready ->
                    OutlinedButton(ready.onPlay, Modifier.heightIn(min = 48.dp).focusHighlight()) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                        Text(ready.label, Modifier.padding(start = Space.xs))
                    }
                }
            }
        }
        BackButton(onBackClick, Modifier.safeDrawingPadding().padding(Space.xxs))
    }
}

/** Phones show the poster, which fits their screen. */
@Composable
private fun WaitingBackdrop(model: PlayWhenReadyModel) {
    val images = LocalImageProvider.current
    val isWide = hasWideDetails
    val pictures = model.pictures
    val background = colors.background
    Box(Modifier.fillMaxSize()) {
        TitlePicture(
            url = model.storedId?.let { if (isWide) images.url("backdrop", it, 1280) else images.url("poster", it, 600) },
            earlierUrl = if (isWide) pictures.backdropUrl ?: pictures.posterUrl else pictures.posterUrl ?: pictures.backdropUrl,
            modifier = Modifier.fillMaxSize(),
            fadeMillis = Motion.SCREEN,
            alignment = Alignment.TopCenter,
        )
        Spacer(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0f to background.copy(alpha = 0.4f),
                    0.3f to background.copy(alpha = 0.3f),
                    0.7f to background.copy(alpha = 0.9f),
                    1f to background,
                ),
            ),
        )
    }
}
