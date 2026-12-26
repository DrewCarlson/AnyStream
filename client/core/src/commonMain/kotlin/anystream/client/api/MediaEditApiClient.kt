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

import anystream.models.ImageType
import anystream.models.MetadataId
import anystream.models.api.ChooseEpisodeOrderBody
import anystream.models.api.ChooseImageBody
import anystream.models.api.EpisodeOrderOption
import anystream.models.api.EpisodeOrdersResponse
import anystream.models.api.ImageOption
import anystream.models.api.ImageOptionsResponse
import anystream.models.api.MediaEditBody
import anystream.models.api.MediaEditResponse
import anystream.models.api.MediaField
import anystream.models.api.Notification
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlin.time.Clock

/** What users with the permission to manage the collection can change about a title. */
class MediaEditApiClient(
    private val core: AnyStreamApiCore,
) {
    private val ownImageChanges = MutableSharedFlow<Notification.MediaImageChanged>(extraBufferCapacity = 16)

    /** Those that were made here, which the server might only tell later. */
    val imageChanges: SharedFlow<Notification.MediaImageChanged> = ownImageChanges.asSharedFlow()

    suspend fun find(id: MetadataId): MediaEditResponse = core.http.get("/api/media/$id/edit").bodyOrThrow()

    /** Enters the values of [changes], or gives a field back to the provider when it is null. */
    suspend fun edit(
        id: MetadataId,
        changes: Map<MediaField, String?>,
    ) {
        core.cache.changing("$LIBRARIES_PATH/", COLLECTIONS_PATH) {
            core.http
                .patch("/api/media/$id/edit") {
                    contentType(ContentType.Application.Json)
                    setBody(MediaEditBody(changes))
                }.orThrow()
        }
    }

    /** The ways to arrange the episodes of the show [id] in seasons. */
    suspend fun findEpisodeOrders(id: MetadataId): EpisodeOrdersResponse = core.http.get("/api/media/$id/episode-order").bodyOrThrow()

    /**
     * Moves the episodes of the show [id] to another order, which is done when [EpisodeOrdersResponse.isUpdating] is false.
     *
     * @param matchFiles whether the names of the files are numbered in this order too, and have to be matched again by it.
     */
    suspend fun chooseEpisodeOrder(
        id: MetadataId,
        order: EpisodeOrderOption,
        matchFiles: Boolean = false,
    ) {
        core.cache.changing("$LIBRARIES_PATH/", COLLECTIONS_PATH) {
            core.http
                .put("/api/media/$id/episode-order") {
                    contentType(ContentType.Application.Json)
                    setBody(ChooseEpisodeOrderBody(order.id, matchFiles))
                }.orThrow()
        }
    }

    /** Lets the server choose the order by the files of the show again. */
    suspend fun resetEpisodeOrder(id: MetadataId) {
        core.cache.changing("$LIBRARIES_PATH/", COLLECTIONS_PATH) {
            core.http.delete("/api/media/$id/episode-order").orThrow()
        }
    }

    suspend fun findImages(id: MetadataId): ImageOptionsResponse = core.http.get("/api/media/$id/images").bodyOrThrow()

    suspend fun chooseImage(
        id: MetadataId,
        option: ImageOption,
    ) {
        core.http
            .put(imagePath(id, option.type)) {
                contentType(ContentType.Application.Json)
                setBody(ChooseImageBody(id = option.id, url = option.url.takeIf { option.id == null }))
            }.orThrow()
        onImageChanged(id, option.type)
    }

    suspend fun uploadImage(
        id: MetadataId,
        type: ImageType,
        bytes: ByteArray,
    ) {
        core.http
            .post(imagePath(id, type)) {
                contentType(ContentType.Application.OctetStream)
                setBody(bytes)
            }.orThrow()
        onImageChanged(id, type)
    }

    /** Shows the picture again that the title has when nobody chooses one. */
    suspend fun resetImage(
        id: MetadataId,
        type: ImageType,
    ) {
        core.http.delete(imagePath(id, type)).orThrow()
        onImageChanged(id, type)
    }

    private suspend fun onImageChanged(
        id: MetadataId,
        type: ImageType,
    ) = ownImageChanges.emit(Notification.MediaImageChanged(id, type, Clock.System.now().toEpochMilliseconds()))

    private fun imagePath(
        id: MetadataId,
        type: ImageType,
    ) = "/api/media/$id/images/${type.name.lowercase()}"
}
