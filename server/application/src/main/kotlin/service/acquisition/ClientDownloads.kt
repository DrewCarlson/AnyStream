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
package anystream.service.acquisition

import anystream.acquisition.download.ConnectedDownloadClient
import anystream.acquisition.download.DownloadClientException
import anystream.acquisition.download.DownloadClients
import anystream.acquisition.download.DownloadRequest
import anystream.acquisition.download.toModel
import anystream.di.ServerScope
import anystream.models.DownloadClientId
import anystream.models.api.AddClientDownloadBody
import anystream.models.api.AddClientDownloadResponse
import anystream.models.api.ClientDownloadFilesResponse
import anystream.models.api.ClientDownloadInfo
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.ClientDownloadsResponse
import anystream.models.api.ClientStatus
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

private const val TAG = "anystream-"
private const val UNNAMED = "Download"

class ClientDownloadsException(
    val problem: ClientDownloadsProblem,
    cause: Throwable? = null,
) : Exception("Download client: $problem", cause)

/**
 * Everything that is in the download clients, also what others have added there. Changes throw a [ClientDownloadsException]
 * when they don't work.
 */
@SingleIn(ServerScope::class)
@Inject
class ClientDownloads(
    private val clients: DownloadClients,
    private val sources: DownloadSourceReader,
) {
    /** A client that can't be asked doesn't hide the downloads of the other one. */
    suspend fun findAll(): ClientDownloadsResponse {
        val answers = coroutineScope { clients.findEnabled().map { async { findAll(it) } }.awaitAll() }
        return ClientDownloadsResponse(
            clients = answers.map { (status) -> status },
            downloads = answers.flatMap { (_, downloads) -> downloads },
        )
    }

    private suspend fun findAll(connection: ConnectedDownloadClient): Pair<ClientStatus, List<ClientDownloadInfo>> {
        val settings = connection.settings
        var problem: ClientDownloadsProblem? = null
        val downloads = try {
            connection.ask {
                val client = this
                list(onlyOwn = false).map { it.toModel(client) }
            }
        } catch (e: DownloadClientException) {
            problem = e.problem.toModel()
            emptyList()
        }
        val status = ClientStatus(
            id = settings.id,
            name = settings.name,
            type = settings.type,
            protocol = settings.protocol,
            isWorking = problem == null,
            problem = problem,
            bytesPerSecond = downloads.sumOf { it.bytesPerSecond },
            uploadBytesPerSecond = downloads.sumOf { it.uploadBytesPerSecond },
        )
        return status to downloads
    }

    suspend fun findFiles(
        clientId: DownloadClientId,
        id: String,
    ): ClientDownloadFilesResponse = askAbout(clientId, id) { ask { ClientDownloadFilesResponse(findFiles(id).map { it.toModel() }) } }

    /** Without a title, so the server only shows it and does nothing else with it. */
    suspend fun add(body: AddClientDownloadBody): AddClientDownloadResponse {
        val added = sources.read(body)
        val connection = clients.findEnabled(added.source.protocol.toModel())
            ?: throw ClientDownloadsException(ClientDownloadsProblem.NOT_CONFIGURED)
        val request = DownloadRequest(added.source, tag = TAG + ObjectId.next(), name = added.name ?: UNNAMED)
        return AddClientDownloadResponse(connection.settings.id, translateProblems { connection.ask { add(request) } })
    }

    suspend fun pause(
        clientId: DownloadClientId,
        id: String,
    ) = askAbout(clientId, id) { ask { pause(id) } }

    suspend fun resume(
        clientId: DownloadClientId,
        id: String,
    ) = askAbout(clientId, id) { ask { resume(id) } }

    suspend fun remove(
        clientId: DownloadClientId,
        id: String,
        withFiles: Boolean,
    ) = askAbout(clientId, id) { remove(id, withFiles) }

    /** Clients accept changes of downloads that they don't have, and some ids stand for all of them. */
    private suspend fun <T> askAbout(
        clientId: DownloadClientId,
        id: String,
        request: suspend ConnectedDownloadClient.() -> T,
    ): T {
        val connection = clients.find(clientId)?.takeIf { it.settings.isEnabled }
            ?: throw ClientDownloadsException(ClientDownloadsProblem.NOT_CONFIGURED)
        return translateProblems {
            val found = connection.ask { find(ids = setOf(id)) }
            if (found.none { it.id == id }) {
                throw ClientDownloadsException(ClientDownloadsProblem.NOT_FOUND)
            }
            connection.request()
        }
    }

    private inline fun <T> translateProblems(request: () -> T): T =
        try {
            request()
        } catch (e: DownloadClientException) {
            throw ClientDownloadsException(e.problem.toModel(), e)
        }
}
