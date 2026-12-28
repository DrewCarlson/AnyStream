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

import anystream.acquisition.download.AlreadyAddedException
import anystream.acquisition.download.ClientDownload
import anystream.acquisition.download.ClientDownloadState
import anystream.acquisition.download.ClientFile
import anystream.acquisition.download.DownloadClient
import anystream.acquisition.download.DownloadClientAbilities
import anystream.acquisition.download.DownloadClientConfig
import anystream.acquisition.download.DownloadClientException
import anystream.acquisition.download.DownloadClientFactory
import anystream.acquisition.download.DownloadClientProblem
import anystream.acquisition.download.DownloadClientStatus
import anystream.acquisition.download.DownloadRequest
import anystream.acquisition.provider.ReleaseProtocol
import anystream.models.DownloadClientType
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** A program that downloads, which keeps its state when the server connects to it again. */
class FakeDownloadProgram(
    val secret: String = "right password",
) {
    val downloads = ConcurrentHashMap<String, ClientDownload>()
    val files = ConcurrentHashMap<String, List<ClientFile>>()
    val requests = CopyOnWriteArrayList<DownloadRequest>()

    /** Everything that was changed, like `pause abc`. */
    val changes = CopyOnWriteArrayList<String>()

    /** Those that the server left out, by the download. */
    val skippedFiles = ConcurrentHashMap<String, Set<Int>>()

    /** With what the server connected, the latest one last. */
    val configs = CopyOnWriteArrayList<DownloadClientConfig>()

    /** How often it was asked with a wrong password. */
    val refusedLogins = CopyOnWriteArrayList<String>()

    @Volatile
    var status = DownloadClientStatus("5.1.0")

    /** What all requests fail with. */
    @Volatile
    var problem: DownloadClientProblem? = null

    fun add(
        id: String,
        state: ClientDownloadState = ClientDownloadState.DOWNLOADING,
        change: ClientDownload.() -> Unit = {},
    ) {
        downloads[id] = ClientDownload(id, "Name of $id", state).apply(change)
    }

    /** What the program does by itself. */
    fun update(
        id: String,
        state: ClientDownloadState,
        change: ClientDownload.() -> Unit = {},
    ) {
        val present = downloads.getValue(id)
        downloads[id] = ClientDownload(id, present.name, state).apply {
            tags = present.tags
            category = present.category
            isOwn = present.isOwn
            sizeBytes = present.sizeBytes
            leftBytes = present.leftBytes
            folder = present.folder
            isFolderExclusive = present.isFolderExclusive
            infoHashes = present.infoHashes
            isPrivate = present.isPrivate
            change()
        }
    }
}

class FakeDownloadClients(
    val qBittorrent: FakeDownloadProgram = FakeDownloadProgram(),
    val sabnzbd: FakeDownloadProgram = FakeDownloadProgram(secret = "right key"),
) : DownloadClientFactory {
    override fun create(
        type: DownloadClientType,
        config: DownloadClientConfig,
    ): DownloadClient =
        when (type) {
            DownloadClientType.QBITTORRENT -> FakeDownloadClient(qBittorrent, config, ReleaseProtocol.TORRENT)
            DownloadClientType.SABNZBD -> FakeDownloadClient(sabnzbd, config, ReleaseProtocol.USENET)
        }
}

class FakeDownloadClient(
    private val program: FakeDownloadProgram,
    private val config: DownloadClientConfig,
    override val protocol: ReleaseProtocol,
) : DownloadClient {
    init {
        program.configs += config
    }

    override val id: String = config.id
    override val name: String = config.name
    override val abilities = DownloadClientAbilities().apply {
        val isTorrentClient = protocol == ReleaseProtocol.TORRENT
        canChooseFolder = isTorrentClient
        canSkipFiles = isTorrentClient
        seeds = isTorrentClient
        listsFinalFiles = isTorrentClient
        deletesFinishedFiles = isTorrentClient
    }

    override suspend fun check(): DownloadClientStatus = answer { status }

    override suspend fun findFreeBytes(): Long? = answer { status.freeBytes }

    override suspend fun add(request: DownloadRequest): String =
        answer {
            downloads.values.find { request.tag in it.tags }?.let { return@answer it.id }
            // Everything with the same name is the same download here.
            downloads.values.find { it.name == request.name }?.let { throw AlreadyAddedException(it.id) }
            requests += request
            val id = "added-${requests.size}"
            downloads[id] = ClientDownload(id, request.name, ClientDownloadState.QUEUED).apply {
                tags = setOf(request.tag)
                category = config.category
                isOwn = true
            }
            id
        }

    override suspend fun list(onlyOwn: Boolean): List<ClientDownload> =
        answer { downloads.values.filter { it.isOwn || !onlyOwn }.sortedBy { it.id } }

    override suspend fun find(
        tag: String?,
        ids: Set<String>,
        infoHashes: Set<String>,
    ): List<ClientDownload> =
        // Like some programs, which take "all" for everything.
        answer { downloads.values.filter { tag in it.tags || it.id in ids || "all" in ids || it.infoHashes.any(infoHashes::contains) } }

    override suspend fun findFiles(id: String): List<ClientFile> = answer { files[id].orEmpty() }

    override suspend fun start(
        id: String,
        skippedFiles: Set<Int>,
    ) {
        program.skippedFiles[id] = skippedFiles
        change("start $id")
    }

    override suspend fun pause(id: String) = change("pause $id")

    override suspend fun resume(id: String) = change("resume $id")

    override suspend fun remove(
        id: String,
        withFiles: Boolean,
    ) {
        change("remove $id" + if (withFiles) " with files" else "")
        program.downloads.remove(id)
    }

    private fun change(text: String) {
        answer { changes += text }
    }

    private inline fun <T> answer(request: FakeDownloadProgram.() -> T): T {
        program.problem?.let { throw DownloadClientException(it, "Failed") }
        if (config.secret != program.secret) {
            program.refusedLogins += config.secret.orEmpty()
            throw DownloadClientException(DownloadClientProblem.LOGIN_REFUSED, "Wrong password")
        }
        return program.request()
    }
}
