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
package anystream.ui.media

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.models.api.Scene
import anystream.ui.components.MediaImage
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.focusHighlight
import anystream.ui.util.focusShape
import anystream.ui.util.playsWithKey
import anystream.ui.util.windowSize
import anystream.util.formatted

private val sceneWidth: Dp
    @Composable get() = if (LocalKeyFocus.current.isTelevision) windowSize.stillWidth else 208.dp

/** The chapters of a movie, each one plays from there. */
@Composable
internal fun SceneRow(
    scenes: List<Scene>,
    onSceneClick: (Scene) -> Unit,
    modifier: Modifier = Modifier,
) {
    SectionRow("Scenes", scenes, key = { it.start.toString() }, modifier) { scene ->
        Column(
            modifier = Modifier
                .focusHighlight()
                .focusShape(Corners.medium)
                .playsWithKey { onSceneClick(scene) }
                .clickable(onClickLabel = "Play from here", role = Role.Button) { onSceneClick(scene) }
                .padding(Space.xxs)
                .width(sceneWidth),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            MediaImage(
                urls = remember(scene.pictureUrl) { listOf(scene.pictureUrl) },
                title = "",
                modifier = Modifier
                    .padding(bottom = Space.xxs)
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(Corners.small),
            )
            Text(
                text = scene.title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(scene.start.formatted(), style = MaterialTheme.typography.bodySmall, color = SecondaryTextColor)
        }
    }
}
