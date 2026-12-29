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

import anystream.acquisition.AcquisitionException
import anystream.acquisition.download.ConnectedDownloadClient
import anystream.acquisition.download.DownloadClientException
import anystream.acquisition.download.DownloadClients
import anystream.acquisition.download.toModel
import anystream.acquisition.importing.DownloadContents
import anystream.acquisition.importing.OtherUse
import anystream.acquisition.provider.DownloadSource
import anystream.acquisition.tracking.AcquisitionQueue
import anystream.acquisition.tracking.Requester
import anystream.acquisition.tracking.canPause
import anystream.db.AcquisitionDao
import anystream.di.ServerScope
import anystream.models.AcquisitionId
import anystream.models.AcquisitionRow
import anystream.models.ContentAccess
import anystream.models.DownloadClientId
import anystream.models.UserId
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AddClientDownloadBody
import anystream.models.api.AddClientDownloadResponse
import anystream.models.api.ClientDownloadFilesResponse
import anystream.models.api.ClientDownloadInfo
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.ClientDownloadsResponse
import anystream.models.api.ClientStatus
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

class ClientDownloadsException(
    val problem: ClientDownloadsProblem,
    cause: Throwable? = null,
) : Exception("Download client: $problem", cause)

class DownloadForClient(
    val clientId: DownloadClientId,
    val source: DownloadSource,
    /** Null when only the source has one. */
    val name: String?,
)

/**
 * Everything that is in the download clients, also what others have added there. Only for people who can see every title.
 * Changes throw a [ClientDownloadsException] when they don't work. Those that the server takes care of are changed through
 * its queue, which would otherwise take them for lost.
 */
@SingleIn(ServerScope::class)
@Inject
class ClientDownloads(
    private val clients: DownloadClients,
    private val sources: DownloadSourceReader,
    private val queue: AcquisitionQueue,
    private val acquisitions: AcquisitionDao,
    private val contents: DownloadContents,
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
            val known = acquisitions.findByClient(settings.id)
            connection.ask {
                val client = this
                list(onlyOwn = false).map { download ->
                    val present = known[download.id]
                    // Others are changed directly.
                    val canPause = present?.takeIf { it.isOwn }?.canPause(download.state.toModel()) ?: true
                    download.toModel(client, present?.id, canPause)
                }
            }
        } catch (e: DownloadClientException) {
            problem = e.problem.toModel()
            emptyList()
        }
        val counted = downloads.filter { it.isOfServer }
        val status = ClientStatus(
            id = settings.id,
            name = settings.name,
            type = settings.type,
            protocol = settings.protocol,
            isWorking = problem == null,
            problem = problem,
            bytesPerSecond = counted.sumOf { it.bytesPerSecond },
            uploadBytesPerSecond = counted.sumOf { it.uploadBytesPerSecond },
        )
        return status to downloads
    }

    suspend fun findFiles(
        clientId: DownloadClientId,
        id: String,
    ): ClientDownloadFilesResponse = askAbout(clientId, id) { ask { ClientDownloadFilesResponse(findFiles(id).map { it.toModel() }) } }

    /** Without a title, so the server only shows it and does nothing else with it. */
    suspend fun add(
        body: AddClientDownloadBody,
        userId: UserId?,
    ): AddClientDownloadResponse {
        val added = read(body.link, body.file, body.fileName)
        val requester = Requester(userId, ContentAccess.All)
        val acquisition = translateProblems { queue.add(added.source, added.name, target = null, requester, body.password, body.seeds) }
        return AddClientDownloadResponse(added.clientId, acquisition.id)
    }

    /** What a person wants to download, see [DownloadSourceReader.read]. Fails when there is no client for it. */
    suspend fun read(
        link: String?,
        file: String?,
        fileName: String?,
    ): DownloadForClient {
        val added = sources.read(link, file, fileName)
        val connection = clients.findEnabled(added.source.protocol.toModel())
            ?: throw ClientDownloadsException(ClientDownloadsProblem.NOT_CONFIGURED)
        return DownloadForClient(connection.settings.id, added.source, added.name)
    }

    suspend fun pause(
        clientId: DownloadClientId,
        id: String,
    ) = askAbout(clientId, id) {
        val own = findOwn(clientId, id)
        if (own == null) ask { pause(id) } else queue.pause(own, ContentAccess.All)
    }

    suspend fun resume(
        clientId: DownloadClientId,
        id: String,
    ) = askAbout(clientId, id) {
        val own = findOwn(clientId, id)
        if (own == null) ask { resume(id) } else queue.resume(own, ContentAccess.All)
    }

    suspend fun remove(
        clientId: DownloadClientId,
        id: String,
        withFiles: Boolean,
        userId: UserId?,
    ) = askAbout(clientId, id) {
        val own = findOwn(clientId, id)
        if (own == null) {
            if (withFiles && abilities.seeds) {
                when (contents.findOtherUse(clientId, id)) {
                    OtherUse.NONE -> Unit
                    OtherUse.POSSIBLE -> throw ClientDownloadsException(ClientDownloadsProblem.FILES_MAYBE_SHARED)
                    OtherUse.CERTAIN -> throw ClientDownloadsException(ClientDownloadsProblem.FILES_SHARED)
                }
            }
            remove(id, withFiles)
        } else {
            queue.remove(own, withFiles, isBlocked = false, Requester(userId, ContentAccess.All))
        }
    }

    /** Null when the server doesn't take care of the download, or not anymore. */
    private suspend fun findOwn(
        clientId: DownloadClientId,
        id: String,
    ): AcquisitionId? = acquisitions.findByClient(clientId)[id]?.takeIf { it.isOwn }?.id

    private val AcquisitionRow.isOwn: Boolean get() = !isBorrowed && !state.isFinal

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
        } catch (e: AcquisitionException) {
            val problem = when (e.problem) {
                AcquisitionProblem.DOWNLOAD_NOT_FOUND -> ClientDownloadsProblem.NOT_FOUND
                AcquisitionProblem.ALREADY_DOWNLOADING -> ClientDownloadsProblem.ALREADY_ADDED
                AcquisitionProblem.FILES_SHARED -> ClientDownloadsProblem.FILES_SHARED
                AcquisitionProblem.FILES_MAYBE_SHARED -> ClientDownloadsProblem.FILES_MAYBE_SHARED
                else -> ClientDownloadsProblem.REFUSED
            }
            throw ClientDownloadsException(problem, e)
        }
}
