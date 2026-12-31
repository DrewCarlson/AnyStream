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
package anystream.service.health

import anystream.acquisition.automation.AutomationState
import anystream.acquisition.automation.ClockCheck
import anystream.acquisition.download.ConnectedDownloadClient
import anystream.acquisition.download.DownloadClients
import anystream.config.AnyStreamConfig
import anystream.db.AcquisitionDao
import anystream.db.LibraryDao
import anystream.db.SettingsDao
import anystream.db.util.awaitFirstOrNull
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.api.DownloadClientCheck
import anystream.models.api.HealthCheck
import anystream.models.api.HealthStatus
import anystream.service.acquisition.DOWNLOAD_CLIENT_CHECK
import anystream.service.acquisition.ProviderSettings
import anystream.service.acquisition.checkAutomation
import anystream.service.acquisition.checkDownloadClients
import anystream.service.acquisition.checkReleaseProviders
import anystream.service.acquisition.checkWaitingDownloads
import anystream.service.backup.DatabaseBackups
import anystream.service.settings.SettingsService
import anystream.service.stream.preview.PreviewGenerator
import anystream.service.tasks.ServerTasks
import anystream.settings.ServerSettings
import anystream.util.CheckRunner
import anystream.util.isHiddenFromLibrary
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.plus
import org.jooq.DSLContext
import org.slf4j.LoggerFactory
import java.nio.file.FileSystem
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import kotlin.io.path.exists
import kotlin.io.path.fileStore
import kotlin.io.path.isDirectory
import kotlin.io.path.isReadable
import kotlin.io.path.isWritable
import kotlin.io.path.name
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

private val TIMEOUT = 5.seconds
private const val GIGABYTE = 1_000_000_000L
private const val LITTLE_SPACE = 5 * GIGABYTE
private const val TOO_LITTLE_SPACE = GIGABYTE / 5

@SingleIn(ServerScope::class)
@Inject
class ServerHealth(
    private val config: AnyStreamConfig,
    private val db: DSLContext,
    private val libraryDao: LibraryDao,
    private val settings: SettingsDao,
    private val settingsService: SettingsService,
    private val backups: DatabaseBackups,
    private val tasks: ServerTasks,
    private val previewGenerator: PreviewGenerator,
    private val downloadClients: DownloadClients,
    private val acquisitions: AcquisitionDao,
    private val providers: ProviderSettings,
    private val automation: AutomationState,
    private val clockCheck: ClockCheck,
    private val fs: FileSystem,
    scope: CoroutineScope,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val runner = CheckRunner(scope + Dispatchers.IO, TIMEOUT)

    /** Whether the server can answer requests at all, nothing else would be solved by starting it again. */
    suspend fun isAvailable(): Boolean = checkDatabase().status == HealthStatus.OK

    suspend fun check(): List<HealthCheck> =
        coroutineScope {
            val database = async { checkDatabase() }
            val checks = listOf(
                async {
                    check("FFmpeg", "ffmpeg") {
                        if (previewGenerator.isAvailable()) {
                            HealthStatus.OK to "Working"
                        } else {
                            HealthStatus.ERROR to
                                "FFmpeg doesn't start, so videos can't be analyzed or transcoded. " +
                                "Check ffmpeg and ffprobe in ${config.paths.ffmpeg}."
                        }
                    }
                },
                async { checkStorage("Data folder", "data", config.paths.data) },
                async { checkStorage("Transcoding folder", "transcode", config.paths.transcode) },
                async { check("Backups", "backups") { checkBackups() } },
            )
            val stored = if (database.await().status == HealthStatus.OK) findStoredChecks() else emptyList()
            listOf(database.await()) + checks.awaitAll() + stored
        }

    private suspend fun findStoredChecks(): List<HealthCheck> {
        val libraries = checkLibraries()
        // Nothing gets into a folder that is missing, which is told already.
        val unusable = libraries.filterValues { it.status == HealthStatus.ERROR }.keys
        return libraries.values + checkClients(unusable) + checkDownloads() + checkReleases() + checkRestart()
    }

    private suspend fun checkReleases(): List<HealthCheck> {
        val sites = providers.findAll()
        val automatic = checkAutomation(
            state = automation.find(),
            isClockWrong = clockCheck.isWrong,
            hasProviders = sites.any { it.settings.isEnabled && !it.isGone },
            hasClients = downloadClients.findEnabled().isNotEmpty(),
        )
        return automatic + checkReleaseProviders(sites)
    }

    private suspend fun checkRestart(): List<HealthCheck> {
        val text = when (val count = settingsService.countWaiting()) {
            0 -> return emptyList()
            1 -> "1 changed setting needs a restart of the server"
            else -> "$count changed settings need a restart of the server"
        }
        return listOf(HealthCheck(HealthCheck.RESTART, HealthStatus.WARNING, text))
    }

    private suspend fun checkDownloads(): List<HealthCheck> {
        val waiting = acquisitions.findRelevant(ContentAccess.All).map { it.acquisition }
        if (waiting.isEmpty()) return emptyList()
        return checkWaitingDownloads(waiting, libraryDao.fetchLibraries().associate { it.id to it.name }, Clock.System.now())
    }

    private suspend fun checkDatabase(): HealthCheck =
        check("Database", "database") {
            db.selectOne().awaitFirstOrNull()
            HealthStatus.OK to "Working"
        }

    private suspend fun checkStorage(
        name: String,
        id: String,
        path: Path,
    ): HealthCheck =
        check(name, id) {
            // It is only created when it is needed.
            val existing = generateSequence(path.toAbsolutePath()) { it.parent }.first { it.exists() }
            val space = existing.fileStore().usableSpace
            val free = "%.1f GB free in %s".format(Locale.ROOT, space.toDouble() / GIGABYTE, path)
            when {
                !existing.isWritable() -> HealthStatus.ERROR to "The server can't write to $path. Check the folder's permissions."
                space < TOO_LITTLE_SPACE -> HealthStatus.ERROR to free
                space < LITTLE_SPACE -> HealthStatus.WARNING to free
                else -> HealthStatus.OK to free
            }
        }

    /** By the path of the folder, which several libraries can have. */
    private suspend fun checkLibraries(): Map<String, HealthCheck> =
        coroutineScope {
            libraryDao
                .fetchLibraryRootDirectories()
                .distinctBy { it.filePath }
                .map { root ->
                    async {
                        root.filePath to check("Library folder", "library ${root.id.value}") {
                            val path = fs.getPath(root.filePath)
                            when {
                                !path.isDirectory() -> {
                                    HealthStatus.ERROR to "$path is missing. Check that its disk is connected."
                                }

                                !path.isReadable() -> {
                                    HealthStatus.ERROR to "The server can't read $path. Check the folder's permissions."
                                }

                                Files.newDirectoryStream(path).use { files -> files.all { isHiddenFromLibrary(it.name) } } -> {
                                    HealthStatus.WARNING to
                                        "$path is empty. Check that its disk is connected."
                                }

                                else -> {
                                    HealthStatus.OK to path.toString()
                                }
                            }
                        }
                    }
                }.awaitAll()
                .toMap()
        }

    private suspend fun checkClients(unusableFolders: Set<String>): List<HealthCheck> =
        coroutineScope {
            val results = downloadClients
                .findEnabled()
                .map { async { it.settings.name to ask(it) } }
                .awaitAll()
            val failed = results.mapNotNull { (name, result) ->
                when {
                    result == null -> "$name didn't answer after ${TIMEOUT.inWholeSeconds} seconds"
                    result.isFailure -> "$name couldn't be checked"
                    else -> null
                }
            }
            val answers = results.mapNotNull { (name, result) -> result?.getOrNull()?.let { name to it } }
            failed.map { HealthCheck(DOWNLOAD_CLIENT_CHECK, HealthStatus.ERROR, it) } + checkDownloadClients(answers, unusableFolders)
        }

    /** Null when it takes too long. */
    private suspend fun ask(client: ConnectedDownloadClient): Result<DownloadClientCheck>? {
        val id = "download client ${client.settings.id.value}"
        return runner.run(id) { downloadClients.check(client) }?.onFailure { logger.warn("The check '{}' failed", id, it) }
    }

    private suspend fun checkBackups(): Pair<HealthStatus, String> {
        val interval = settings.get(ServerSettings.BackupInterval)
        val state = backups.get()
        val problem = tasks.backupProblem
        val now = Clock.System.now()
        // Without copied files, and those from when the clock was wrong.
        val last = state.backups.firstOrNull { it.reason != null && it.createdAt <= now }?.createdAt
        return when {
            state.lastRestore?.problem != null -> {
                HealthStatus.ERROR to "Couldn't restore the database. ${state.lastRestore?.problem}"
            }

            !interval.isPositive() -> {
                HealthStatus.WARNING to "Automatic backups are off"
            }

            problem != null -> {
                HealthStatus.ERROR to "The last automatic backup to ${state.folder} failed. $problem"
            }

            // The first one is made soon after the server started.
            last == null -> {
                HealthStatus.OK to "No backups yet"
            }

            now - last > interval * 2 + 1.hours -> {
                HealthStatus.WARNING to "The latest backup is out of date"
            }

            else -> {
                HealthStatus.OK to "Up to date"
            }
        }
    }

    private suspend fun check(
        name: String,
        id: String,
        block: suspend () -> Pair<HealthStatus, String>,
    ): HealthCheck {
        val result = runner.run(id, block)
            ?: return HealthCheck(name, HealthStatus.ERROR, "No answer after ${TIMEOUT.inWholeSeconds} seconds")
        val (status, message) = result.getOrElse {
            logger.warn("The check '{}' failed", id, it)
            HealthStatus.ERROR to (it.message ?: it.toString())
        }
        return HealthCheck(name, status, message)
    }
}
