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
package anystream.presentation.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import anystream.client.AnyStreamClient
import anystream.models.MediaLinkId
import anystream.models.api.Scene

/** The chapters of the file that the play button is about. */
data class SceneListModel(
    val mediaLinkId: MediaLinkId,
    val scenes: List<Scene>,
)

/** @return null while they load and when there are none. */
@Composable
internal fun produceScenes(
    client: AnyStreamClient,
    mediaLinkId: MediaLinkId?,
): SceneListModel? {
    val scenes by produceState<SceneListModel?>(null, mediaLinkId) {
        value = null
        val id = mediaLinkId ?: return@produceState
        value = client.scenes
            .getScenes(id)
            .ifEmpty { null }
            ?.let { SceneListModel(id, it) }
    }
    return scenes
}
