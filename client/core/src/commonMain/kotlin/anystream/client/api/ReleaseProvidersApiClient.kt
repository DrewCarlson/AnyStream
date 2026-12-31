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

import anystream.client.AnyStreamClientException
import anystream.models.ReleaseProviderId
import anystream.models.api.NewReleaseProviderBody
import anystream.models.api.ReleaseProviderBody
import anystream.models.api.ReleaseProviderCheck
import anystream.models.api.ReleaseProviderInfo
import anystream.models.api.ReleaseProvidersResponse
import anystream.models.api.SiteCatalog
import io.ktor.client.plugins.timeout
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess
import kotlin.time.Duration.Companion.seconds

/** The server waits up to 90 seconds for searches that are still running. */
private val REMOVE_TIMEOUT = 100.seconds

/** The settings of the sites that the server searches for releases. [AcquisitionsApiClient] searches them. */
class ReleaseProvidersApiClient(
    private val core: AnyStreamApiCore,
) {
    /** Those that were added, also when they're off. Older servers have all that they know. */
    suspend fun getAll(): List<ReleaseProviderInfo> =
        core.http
            .get(PROVIDERS)
            .bodyOrThrow<ReleaseProvidersResponse>()
            .providers

    /** Everything that can be added. Null for older servers, whose sites are always there. */
    suspend fun getCatalog(): SiteCatalog? {
        val response = core.http.get("$PROVIDERS/catalog")
        val isUnknown = response.status == HttpStatusCode.NotFound || response.status == HttpStatusCode.MethodNotAllowed
        return if (isUnknown) null else response.bodyOrThrow<SiteCatalog>()
    }

    suspend fun add(body: NewReleaseProviderBody): ReleaseProviderInfo =
        core.http
            .post(PROVIDERS) { jsonBody(body) }
            .bodyOrThrow()

    /** Tries a site without adding it. */
    suspend fun check(body: NewReleaseProviderBody): ReleaseProviderCheck =
        core.http
            .post("$PROVIDERS/check") { jsonBody(body) }
            .bodyOrThrow()

    /** With its sign-in and what was found there. Downloads and files stay. */
    suspend fun remove(id: ReleaseProviderId) {
        val response = core.http.delete("$PROVIDERS/$id") { timeout { socketTimeoutMillis = REMOVE_TIMEOUT.inWholeMilliseconds } }
        if (!response.status.isSuccess()) throw AnyStreamClientException(response, response.bodyAsText())
    }

    suspend fun update(
        id: ReleaseProviderId,
        body: ReleaseProviderBody,
    ): ReleaseProviderInfo =
        core.http
            .put("$PROVIDERS/$id") { jsonBody(body) }
            .bodyOrThrow()

    /** Tries settings that don't have to be saved. */
    suspend fun check(
        id: ReleaseProviderId,
        body: ReleaseProviderBody,
    ): ReleaseProviderCheck =
        core.http
            .post("$PROVIDERS/$id/check") { jsonBody(body) }
            .bodyOrThrow()

    private companion object {
        const val PROVIDERS = "/api/release-providers"
    }
}
