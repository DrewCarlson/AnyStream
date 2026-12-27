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

import anystream.client.json
import anystream.models.DownloadClientId
import anystream.models.api.AddClientDownloadBody
import anystream.models.api.AddClientDownloadResponse
import anystream.models.api.ClientDownloadFile
import anystream.models.api.ClientDownloadFilesResponse
import anystream.models.api.ClientDownloadsError
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.ClientDownloadsResponse
import anystream.models.api.DownloadClientBody
import anystream.models.api.DownloadClientCheck
import anystream.models.api.DownloadClientInfo
import anystream.models.api.DownloadClientsResponse
import io.ktor.client.call.body
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.encodeURLPathPart
import io.ktor.http.isSuccess
import kotlinx.serialization.SerializationException

/** The server could be asked, but a download client didn't do it. */
class ServerDownloadsException(
    /** Null when only newer servers know it. */
    val problem: ClientDownloadsProblem?,
) : Exception("Download client: $problem")

/**
 * The downloads of the server and the programs it uses for them. [DownloadsApiClient] is for titles that are saved on this device.
 *
 * Everything throws a [ServerDownloadsException] when a download client is the reason that it doesn't work.
 */
class ServerDownloadsApiClient(
    private val core: AnyStreamApiCore,
) {
    suspend fun getDownloads(): ClientDownloadsResponse =
        core.http
            .get(DOWNLOADS)
            .checked()
            .body()

    /** @param link a magnet link, or the address of a torrent or NZB file. */
    suspend fun addLink(link: String): AddClientDownloadResponse = add(AddClientDownloadBody(link = link))

    /** @param content a torrent or NZB file in Base64. */
    suspend fun addFile(
        name: String,
        content: String,
        password: String? = null,
    ): AddClientDownloadResponse = add(AddClientDownloadBody(file = content, fileName = name, password = password))

    private suspend fun add(body: AddClientDownloadBody): AddClientDownloadResponse =
        core.http
            .post(DOWNLOADS) { jsonBody(body) }
            .checked()
            .body()

    suspend fun getFiles(
        clientId: DownloadClientId,
        id: String,
    ): List<ClientDownloadFile> =
        core.http
            .get("${path(clientId, id)}/files")
            .checked()
            .body<ClientDownloadFilesResponse>()
            .files

    suspend fun pause(
        clientId: DownloadClientId,
        id: String,
    ) {
        core.http.post("${path(clientId, id)}/pause").checked()
    }

    suspend fun resume(
        clientId: DownloadClientId,
        id: String,
    ) {
        core.http.post("${path(clientId, id)}/resume").checked()
    }

    suspend fun remove(
        clientId: DownloadClientId,
        id: String,
        withFiles: Boolean = false,
    ) {
        core.http
            .delete(path(clientId, id)) { parameter("withFiles", withFiles) }
            .checked()
    }

    suspend fun getClients(): List<DownloadClientInfo> =
        core.http
            .get(CLIENTS)
            .checked()
            .body<DownloadClientsResponse>()
            .clients

    suspend fun createClient(body: DownloadClientBody): DownloadClientInfo =
        core.http
            .post(CLIENTS) { jsonBody(body) }
            .checked()
            .body()

    suspend fun updateClient(
        id: DownloadClientId,
        body: DownloadClientBody,
    ): DownloadClientInfo =
        core.http
            .put("$CLIENTS/$id") { jsonBody(body) }
            .checked()
            .body()

    /** Its downloads stay in the program. */
    suspend fun deleteClient(id: DownloadClientId) {
        core.http.delete("$CLIENTS/$id").checked()
    }

    /** Tries settings that don't have to be saved. */
    suspend fun checkClient(body: DownloadClientBody): DownloadClientCheck =
        core.http
            .post("$CLIENTS/check") { jsonBody(body) }
            .checked()
            .body()

    /** The client chooses the [id], so it can have any character. */
    private fun path(
        clientId: DownloadClientId,
        id: String,
    ): String = "$DOWNLOADS/$clientId/${id.encodeURLPathPart()}"

    private inline fun <reified T : Any> HttpRequestBuilder.jsonBody(body: T) {
        contentType(ContentType.Application.Json)
        setBody(body)
    }

    private suspend fun HttpResponse.checked(): HttpResponse {
        if (status.isSuccess()) return this
        val answer = bodyAsText()
        val error = try {
            json.decodeFromString<ClientDownloadsError>(answer)
        } catch (_: SerializationException) {
            null
        }
        if (error != null) throw ServerDownloadsException(error.problem)
        orThrow()
        return this
    }

    private companion object {
        const val DOWNLOADS = "/api/client-downloads"
        const val CLIENTS = "/api/download-clients"
    }
}
