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
package anystream.acquisition.download

import anystream.acquisition.KnownSecrets
import anystream.acquisition.SecretStore
import anystream.db.DownloadClientDao
import anystream.di.ServerScope
import anystream.json
import anystream.models.DownloadClientId
import anystream.models.DownloadClientRow
import anystream.models.DownloadProtocol
import anystream.models.api.DownloadClientCheck
import anystream.models.api.DownloadClientWarning
import anystream.models.api.DownloadClientWarningKind
import anystream.models.api.PathMapping
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.nio.file.FileSystem
import java.util.concurrent.ConcurrentHashMap

private const val LITTLE_SPACE = 5_000_000_000L

/** Creates, keeps and checks the clients of the settings. At most one is enabled for each protocol. */
@SingleIn(ServerScope::class)
@Inject
class DownloadClients(
    private val dao: DownloadClientDao,
    private val secrets: SecretStore,
    private val knownSecrets: KnownSecrets,
    private val factory: DownloadClientFactory,
    private val folders: DownloadFolders,
    private val fileSystem: FileSystem,
) {
    private val connected = ConcurrentHashMap<DownloadClientId, ConnectedDownloadClient>()
    private val changed = MutableSharedFlow<DownloadClientId>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** The clients whose settings were saved or deleted. */
    val changes: Flow<DownloadClientId> = changed.asSharedFlow()

    suspend fun findEnabled(): List<ConnectedDownloadClient> = dao.findAll().filter { it.isEnabled }.map(::connect)

    /** Also those that are turned off. */
    suspend fun findAll(): List<ConnectedDownloadClient> = dao.findAll().map(::connect)

    /** The one that new downloads go to. */
    suspend fun findEnabled(protocol: DownloadProtocol): ConnectedDownloadClient? = dao.findEnabled(protocol)?.let(::connect)

    /** Also one that is turned off, whose downloads can still be needed. */
    suspend fun find(id: DownloadClientId): ConnectedDownloadClient? = dao.find(id)?.let(::connect)

    /** Has to be called when settings were saved or deleted. The next one starts anew, also after a refused login. */
    fun forget(id: DownloadClientId) {
        connected.remove(id)?.close()
        changed.tryEmit(id)
    }

    /** The password or API key, which is never logged from then on. Null when there is none, or when it can't be read. */
    fun readSecret(row: DownloadClientRow): String? = row.secret?.let(secrets::decrypt)?.also(knownSecrets::hide)

    /** Tries settings that don't have to be saved, also after a refused login. A saved client is used again when it works. */
    suspend fun test(row: DownloadClientRow): DownloadClientCheck {
        findPresent(row)?.let { return check(it, isTest = true, onlyImports = false) }
        return create(row).use { check(it, isTest = true, onlyImports = false) }
    }

    /** Checks a client without anybody asking for it. Leaves out libraries that don't get any downloads. */
    suspend fun check(connection: ConnectedDownloadClient): DownloadClientCheck = check(connection, isTest = false, onlyImports = true)

    private suspend fun check(
        connection: ConnectedDownloadClient,
        isTest: Boolean,
        onlyImports: Boolean,
    ): DownloadClientCheck {
        val status = try {
            connection.ask(isTest) { check() }
        } catch (e: DownloadClientException) {
            return DownloadClientCheck(isWorking = false, problem = e.problem.toModel())
        }
        // SABnzbd has its own folder for each category, whatever the settings say.
        val chosen = connection.settings.folder.takeIf { connection.abilities.canChooseFolder }
        val folder = chosen ?: status.folder
        val found = folders.check(folder, connection.paths, keepsFiles = connection.abilities.seeds, onlyImports)
        return DownloadClientCheck(
            isWorking = true,
            version = status.version,
            folder = folder,
            serverFolder = found.serverFolder,
            freeBytes = status.freeBytes,
            categories = status.categories,
            warnings = status.findWarnings() + found.warnings,
            libraryFolders = found.libraryFolders,
        )
    }

    private fun findPresent(row: DownloadClientRow): ConnectedDownloadClient? = connected[row.id]?.takeIf { it.settings == row }

    /** Keeps the client until its settings change, and with it that a login was refused. */
    private fun connect(row: DownloadClientRow): ConnectedDownloadClient =
        connected.compute(row.id) { _, present ->
            if (present?.settings == row) return@compute present
            present?.close()
            create(row)
        }!!

    private fun create(row: DownloadClientRow): ConnectedDownloadClient {
        val secret = readSecret(row)
        val paths = PathMapper(json.decodeFromString<List<PathMapping>>(row.pathMappings), fileSystem)
        if (row.secret != null && secret == null) return ConnectedDownloadClient(row, client = null, paths, folders::findLibraryFolders)
        val config = DownloadClientConfig(
            id = row.id.value,
            name = row.name,
            url = row.url.trimEnd('/'),
            username = row.username,
            secret = secret,
            category = row.category,
            folder = row.folder,
        )
        return ConnectedDownloadClient(row, factory.create(row.type, config), paths, folders::findLibraryFolders)
    }
}

private fun DownloadClientStatus.findWarnings(): List<DownloadClientWarning> =
    buildList {
        if (isPaused) add(DownloadClientWarning(DownloadClientWarningKind.PAUSED))
        if (removesDownloads) add(DownloadClientWarning(DownloadClientWarningKind.REMOVES_DOWNLOADS))
        if (isCategoryMissing) add(DownloadClientWarning(DownloadClientWarningKind.CATEGORY_MISSING))
        if (unpacks == false) add(DownloadClientWarning(DownloadClientWarningKind.NOT_UNPACKING))
        if (isDiskFull || (freeBytes ?: Long.MAX_VALUE) < LITTLE_SPACE) add(DownloadClientWarning(DownloadClientWarningKind.LOW_SPACE))
        warnings.mapTo(this) { DownloadClientWarning(DownloadClientWarningKind.MESSAGE, message = it) }
    }
