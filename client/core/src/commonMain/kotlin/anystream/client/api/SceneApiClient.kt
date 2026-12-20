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
package anystream.client.api

import anystream.models.MediaLinkId
import anystream.models.api.Scene
import io.ktor.client.request.get
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

class SceneApiClient(
    private val core: AnyStreamApiCore,
) {
    /** With absolute addresses of the pictures. Empty when there are none or they can't be loaded, as with older servers. */
    suspend fun getScenes(mediaLinkId: MediaLinkId): List<Scene> =
        try {
            core.http
                .get("/api/medialink/${mediaLinkId.value}/scenes")
                .bodyOrThrow<List<Scene>>()
                .map { it.copy(pictureUrl = core.serverUrl + it.pictureUrl) }
        } catch (_: Throwable) {
            // Browsers don't report failed requests as an Exception.
            currentCoroutineContext().ensureActive()
            emptyList()
        }
}
