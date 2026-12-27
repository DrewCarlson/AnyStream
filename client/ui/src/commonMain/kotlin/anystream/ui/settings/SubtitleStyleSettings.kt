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
package anystream.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import anystream.client.SubtitlePreferences
import anystream.models.SubtitleCue
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.systemSubtitleLook
import anystream.ui.video.SubtitleLook
import anystream.ui.video.Subtitles
import anystream.ui.video.toLook
import kotlin.time.Duration.Companion.ZERO

private val exampleCues = listOf(SubtitleCue(ZERO, ZERO, "This is how <i>subtitles</i> look"))

/** Bright and dark, as both are hard to read on. */
private val examplePicture = Brush.verticalGradient(listOf(Color(0xFF9CC4E4), Color(0xFFE9D8B4), Color(0xFF3B4A3A)))

/** How subtitles look with the present [preferences]. Drawn again with the rows below it, as the preferences don't tell about changes. */
@NonRestartableComposable
@Composable
internal fun SubtitlePreview(
    preferences: SubtitlePreferences,
    systemLook: SubtitleLook? = systemSubtitleLook(),
) {
    val style = preferences.style.toLook()
    val usedLook = systemLook?.takeIf { preferences.usesSystemStyle }
    SubtitlePreview(usedLook?.copy(margin = style.margin) ?: style)
}

@Composable
private fun SubtitlePreview(look: SubtitleLook) {
    Box(
        Modifier
            .padding(Space.m)
            // On a TV it stays in sight together with everything that changes it.
            .widthIn(max = if (LocalKeyFocus.current.isTelevision) 220.dp else 360.dp)
            .fillMaxWidth()
            .aspectRatio(16f / 9)
            .clip(Corners.small)
            .background(examplePicture),
    ) { Subtitles(cues = exampleCues, bottomInset = 0.dp, look = look) }
}
