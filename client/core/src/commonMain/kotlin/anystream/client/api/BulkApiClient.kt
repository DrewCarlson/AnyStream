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

import anystream.models.MetadataId
import anystream.models.api.BulkAction
import anystream.models.api.BulkActionBody
import anystream.models.api.BulkActionResponse
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException

/** Changes several titles at once. */
class BulkApiClient(
    private val core: AnyStreamApiCore,
) {
    /**
     * Sends any number of [ids] in parts that the server accepts, and only fails when it can't change the first part.
     *
     * @param target the id of the playlist or collection that the titles are added to.
     */
    suspend fun change(
        action: BulkAction,
        ids: List<MetadataId>,
        target: String? = null,
    ): BulkActionResponse {
        val responses = ids.chunked(BulkActionBody.MAX_TITLES).mapIndexed { index, part ->
            try {
                send(BulkActionBody(part, action, target))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (index == 0) throw e
                BulkActionResponse(failed = part)
            }
        }
        return BulkActionResponse(
            changed = responses.sumOf { it.changed },
            notFound = responses.flatMap { it.notFound },
            failed = responses.flatMap { it.failed },
        )
    }

    private suspend fun send(body: BulkActionBody): BulkActionResponse =
        core.cache.changing(PLAYLISTS_PATH, MUSIC_PLAYLISTS_PATH, COLLECTIONS_PATH) {
            core.http
                .post("/api/media/bulk") {
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }.bodyOrThrow()
        }
}
