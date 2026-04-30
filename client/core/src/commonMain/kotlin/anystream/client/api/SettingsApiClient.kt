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

import anystream.models.api.SettingUpdateRequest
import anystream.models.api.SettingView
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType

class SettingsApiClient(
    private val core: AnyStreamApiCore,
) {
    suspend fun list(tier: String? = null): List<SettingView> =
        core.http
            .get("/api/settings") {
                if (tier != null) parameter("tier", tier)
            }.bodyOrThrow()

    suspend fun get(key: String): SettingView = core.http.get("/api/settings/$key").bodyOrThrow()

    suspend fun update(
        key: String,
        value: String,
    ): SettingView =
        core.http
            .put("/api/settings/$key") {
                contentType(ContentType.Application.Json)
                setBody(SettingUpdateRequest(value))
            }.bodyOrThrow()

    suspend fun reset(key: String): SettingView = core.http.post("/api/settings/$key/reset").bodyOrThrow()
}
