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
package anystream.components.media

import androidx.compose.runtime.Composable
import anystream.components.MediaShelf
import anystream.components.activity.BiIcon
import anystream.models.api.Scene
import anystream.presentation.media.SceneListModel
import anystream.startOver
import anystream.util.formatted
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Img
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

/** The chapters of a movie, each one plays from there. */
@Composable
internal fun MediaScenes(model: SceneListModel) {
    MediaShelf("Scenes", model.scenes, key = { it.start.inWholeMilliseconds }) { scene ->
        SceneCard(scene) { startOver(model.mediaLinkId, scene.start) }
    }
}

@Composable
private fun SceneCard(
    scene: Scene,
    onPlay: () -> Unit,
) {
    Button({
        classes("as-media-scene")
        attr("type", "button")
        attr("aria-label", "Play from ${scene.title}, ${scene.start.formatted()}")
        onClick { onPlay() }
    }) {
        Span({ classes("as-media-episode-image") }) {
            Img(src = scene.pictureUrl, alt = "") { attr("loading", "lazy") }
            BiIcon("bi-play-fill")
        }
        Span({ classes("as-media-scene-title", "text-truncate") }) { Text(scene.title) }
        Span({ classes("as-media-muted") }) { Text(scene.start.formatted()) }
    }
}
