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

import anystream.commands.CommandAcceptance
import anystream.models.MetadataId
import anystream.models.MetadataTarget
import anystream.models.RefreshDepth
import anystream.models.api.RefreshMetadataRequest
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType

class MetadataRefreshApiClient(
    private val core: AnyStreamApiCore,
) {
    suspend fun refresh(
        target: MetadataTarget,
        depth: RefreshDepth,
    ): CommandAcceptance = refresh(target.id, depth)

    suspend fun refresh(
        id: MetadataId,
        depth: RefreshDepth,
    ): CommandAcceptance =
        core.http
            .post("/api/metadata/${id.value}/refresh") {
                contentType(ContentType.Application.Json)
                setBody(RefreshMetadataRequest(depth))
            }.bodyOrThrow()

    suspend fun refetchImages(target: MetadataTarget): CommandAcceptance = refetchImages(target.id)

    suspend fun refetchImages(id: MetadataId): CommandAcceptance =
        core.http
            .post("/api/metadata/${id.value}/refetch-images")
            .bodyOrThrow()
}
