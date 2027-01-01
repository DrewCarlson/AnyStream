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
import anystream.client.findLanguage
import anystream.client.json
import anystream.models.api.SettingActionRequest
import anystream.models.api.SettingActionResult
import anystream.models.api.SettingChange
import anystream.models.api.SettingChanges
import anystream.models.api.SettingPages
import anystream.models.api.SettingRejection
import anystream.models.api.SettingUpdateRequest
import anystream.models.api.SettingValue
import anystream.models.api.SettingValues
import anystream.models.api.SettingView
import io.ktor.client.call.NoTransformationFoundException
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode.Companion.Conflict
import io.ktor.http.HttpStatusCode.Companion.Forbidden
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.http.contentType
import io.ktor.serialization.ContentConvertException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.serialization.SerializationException

enum class SettingsConnection {
    LOADING,

    /** The values are known and can be changed. */
    READY,
    OFFLINE,
    FAILED,

    /** The server is too old. It only has [SettingsApiClient.list]. */
    UNSUPPORTED,
}

/** The settings of the server that the user can see. */
data class SettingsState(
    /** From this device at first, so they can be of an older version of the server. Null when there are none. */
    val pages: SettingPages?,
    /** Empty until the server has answered. Without a connection they can be old. */
    val values: Map<String, SettingValue>,
    val connection: SettingsConnection,
)

sealed interface SettingsAnswer<out T> {
    data class Done<T>(
        val result: T,
    ) : SettingsAnswer<T>

    /** Something was wrong, so nothing was done. */
    data class Refused(
        val rejection: SettingRejection,
    ) : SettingsAnswer<Nothing>
}

class SettingsApiClient(
    private val core: AnyStreamApiCore,
) {
    /** What is described is kept on the device. */
    private val pages: CachedRequest<SettingPages> = core.cache.request(SETTING_PAGES_PATH, isStored = true) { acceptLanguage() }

    /** Only kept in memory, as they contain names of users and networks. */
    private val values: CachedRequest<SettingValues> = core.cache.request(SETTING_VALUES_PATH) { acceptLanguage() }

    /** What is there before the server was asked. */
    fun lastState() = SettingsState(pages.value, emptyMap(), SettingsConnection.LOADING)

    /** Asks the server when it is collected and after each change, also of others. */
    val state: Flow<SettingsState> =
        combine(pages.states, values.states) { pages, values ->
            val connection = findConnection(pages, values)
            val isLoading = connection == SettingsConnection.LOADING
            SettingsState(pages.value, if (isLoading) emptyMap() else values.value?.values.orEmpty(), connection)
        }.distinctUntilChanged()

    /** Whoever collects [state] asks the server again. */
    fun refresh() {
        pages.invalidate()
        values.invalidate()
    }

    /** Saves all [changes] or none. The answer has the new values of these settings. */
    suspend fun save(changes: List<SettingChange>): SettingsAnswer<Map<String, SettingValue>> {
        val owner = core.cache.owner
        try {
            val response = core.http.put(SETTING_VALUES_PATH) {
                acceptLanguage()
                contentType(ContentType.Application.Json)
                setBody(SettingChanges(changes))
            }
            val rejection = response.readRejection()
            val changed = rejection?.values ?: response.bodyOrThrow<SettingValues>().values
            if (changed.isNotEmpty()) values.change(owner) { SettingValues(it.values + changed) }
            return if (rejection != null) SettingsAnswer.Refused(rejection) else SettingsAnswer.Done(changed)
        } catch (e: Throwable) {
            // They can be saved without an answer, or the user can't see them any more.
            refresh()
            throw e
        }
    }

    /** @param values what isn't saved yet. The server uses its own for the others. */
    suspend fun runAction(
        id: String,
        values: List<SettingChange> = emptyList(),
    ): SettingsAnswer<SettingActionResult> {
        val response = core.http.post("/api/settings/actions/$id") {
            acceptLanguage()
            contentType(ContentType.Application.Json)
            setBody(SettingActionRequest(values))
        }
        return response.readRejection()?.let { SettingsAnswer.Refused(it) } ?: SettingsAnswer.Done(response.bodyOrThrow())
    }

    private suspend fun HttpResponse.readRejection(): SettingRejection? =
        if (status == UnprocessableEntity || status == Conflict) json.decodeFromString<SettingRejection>(bodyAsText()) else null

    // The following are for servers without described settings.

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

private fun HttpRequestBuilder.acceptLanguage() = findLanguage()?.let { header(HttpHeaders.AcceptLanguage, it) }

private fun findConnection(
    pages: CachedState<SettingPages>,
    values: CachedState<SettingValues>,
): SettingsConnection {
    val error = pages.error ?: values.error
    return when {
        // An older server takes the path for the name of a setting, which not everybody may see.
        pages.error.status == NotFound || pages.error.status == Forbidden -> SettingsConnection.UNSUPPORTED

        error != null && error.status == null && !error.isUnreadable -> SettingsConnection.OFFLINE

        error != null -> SettingsConnection.FAILED

        pages.value != null && values.isCurrent -> SettingsConnection.READY

        else -> SettingsConnection.LOADING
    }
}

private val Throwable?.status get() = (this as? AnyStreamClientException)?.response?.status

/** Whether there was an answer, but not the expected one. */
private val Throwable.isUnreadable
    get() = this is SerializationException || this is ContentConvertException || this is NoTransformationFoundException
