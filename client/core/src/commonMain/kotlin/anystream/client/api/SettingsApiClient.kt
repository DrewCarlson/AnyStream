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

    suspend fun get(key: String): SettingView =
        core.http.get("/api/settings/$key").bodyOrThrow()

    suspend fun update(key: String, value: String): SettingView =
        core.http
            .put("/api/settings/$key") {
                contentType(ContentType.Application.Json)
                setBody(SettingUpdateRequest(value))
            }.bodyOrThrow()

    suspend fun reset(key: String): SettingView =
        core.http.post("/api/settings/$key/reset").bodyOrThrow()
}
