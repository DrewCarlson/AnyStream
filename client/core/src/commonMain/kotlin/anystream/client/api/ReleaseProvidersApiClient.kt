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

import anystream.models.ReleaseProviderId
import anystream.models.api.ReleaseProviderBody
import anystream.models.api.ReleaseProviderCheck
import anystream.models.api.ReleaseProviderInfo
import anystream.models.api.ReleaseProvidersResponse
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType

/** The settings of the sites that the server searches for releases. [AcquisitionsApiClient] searches them. */
class ReleaseProvidersApiClient(
    private val core: AnyStreamApiCore,
) {
    /** All that the server knows, also those that are off. */
    suspend fun getAll(): List<ReleaseProviderInfo> =
        core.http
            .get(PROVIDERS)
            .bodyOrThrow<ReleaseProvidersResponse>()
            .providers

    suspend fun update(
        id: ReleaseProviderId,
        body: ReleaseProviderBody,
    ): ReleaseProviderInfo =
        core.http
            .put("$PROVIDERS/$id") {
                contentType(ContentType.Application.Json)
                setBody(body)
            }.bodyOrThrow()

    /** Tries settings that don't have to be saved. */
    suspend fun check(
        id: ReleaseProviderId,
        body: ReleaseProviderBody,
    ): ReleaseProviderCheck =
        core.http
            .post("$PROVIDERS/$id/check") {
                contentType(ContentType.Application.Json)
                setBody(body)
            }.bodyOrThrow()

    private companion object {
        const val PROVIDERS = "/api/release-providers"
    }
}
