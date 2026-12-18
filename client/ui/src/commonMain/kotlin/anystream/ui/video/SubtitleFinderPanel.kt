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
package anystream.ui.video

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import anystream.presentation.subtitles.SubtitleFinderModel
import anystream.ui.subtitles.SubtitleFinder
import anystream.ui.theme.Corners
import anystream.ui.theme.colors

/** Replaces the [TracksPanel] until the user goes back to it. */
@Composable
internal fun SubtitleFinderPanel(
    model: SubtitleFinderModel,
    takesFocus: Boolean,
    onClose: () -> Unit,
) {
    @Suppress("DEPRECATION")
    BackHandler(onBack = onClose)
    Box(
        contentAlignment = Alignment.Center,
        // Taps don't reach the controls below it.
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.6f))
            .pointerInput(Unit) { detectTapGestures {} },
    ) {
        SubtitleFinder(
            model = model,
            takesFocus = takesFocus,
            closeLabel = "Back",
            onClose = onClose,
            modifier = Modifier
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(24.dp)
                .widthIn(max = 640.dp)
                .clip(Corners.large)
                .background(colors.surfaceContainer)
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
        )
    }
}
