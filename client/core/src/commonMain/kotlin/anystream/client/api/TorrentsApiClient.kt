/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
import anystream.models.api.AddTorrentBody
import anystream.models.api.TorrentError
import anystream.models.api.TorrentProblem
import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import qbittorrent.models.GlobalTransferInfo
import qbittorrent.models.Torrent
import qbittorrent.models.TorrentFile

/** The server could be asked, but qBittorrent didn't do it. */
class TorrentException(
    val problem: TorrentProblem,
) : Exception("qBittorrent: $problem")

/** The torrents in the qBittorrent of the server. Everything throws a [TorrentException] when that doesn't work. */
class TorrentsApiClient(
    private val core: AnyStreamApiCore,
) {
    suspend fun getGlobalTransferInfo(): GlobalTransferInfo =
        core.http
            .get("/api/torrents/global")
            .checked()
            .body()

    suspend fun getTorrents(): List<Torrent> =
        core.http
            .get("/api/torrents")
            .checked()
            .body()

    suspend fun getTorrentFiles(hash: String): List<TorrentFile> =
        core.http
            .get("/api/torrents/$hash/files")
            .checked()
            .body()

    suspend fun addTorrent(magnetUrl: String) {
        core.http
            .post("/api/torrents") {
                contentType(ContentType.Application.Json)
                setBody(AddTorrentBody(magnetUrl))
            }.checked()
    }

    suspend fun resumeTorrent(hash: String) {
        core.http.post("/api/torrents/$hash/resume").checked()
    }

    suspend fun pauseTorrent(hash: String) {
        core.http.post("/api/torrents/$hash/pause").checked()
    }

    suspend fun deleteTorrent(
        hash: String,
        deleteFiles: Boolean = false,
    ) {
        core.http
            .delete("/api/torrents/$hash") {
                parameter("deleteFiles", deleteFiles)
            }.checked()
    }

    private suspend fun HttpResponse.checked(): HttpResponse {
        if (status.isSuccess()) return this
        val answer = bodyAsText()
        val error = runCatching { json.decodeFromString<TorrentError>(answer) }.getOrNull()
        if (error != null) throw TorrentException(error.problem)
        orThrow()
        return this
    }
}
