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
package anystream.service.backup

import anystream.config.AnyStreamConfig
import anystream.db.DATABASE_LOG_SUFFIXES
import anystream.db.UnusableDatabaseException
import anystream.db.copyAndUpdateDatabase
import anystream.db.copyDatabase
import anystream.db.deleteDatabase
import anystream.db.hasPendingMigrations
import anystream.db.mergeDatabaseLog
import anystream.db.pauseDownloads
import anystream.db.withSuffix
import anystream.di.ServerScope
import anystream.models.api.BackupReason
import anystream.models.api.BackupsResponse
import anystream.models.api.DatabaseBackup
import anystream.models.api.RestoreResult
import anystream.util.ignoreFailure
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.fileStore
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.moveTo
import kotlin.io.path.name
import kotlin.io.path.readLines
import kotlin.io.path.writeText
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.toJavaInstant
import kotlin.time.toKotlinInstant

private const val FOLDER = "backups"
private const val EXTENSION = "db"

/** How many of the backups before updates and restores to keep, each. */
private const val KEPT_AUTOMATIC = 3
private val NAME_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd_HH-mm-ss")

/**
 * Copies of the database in a folder next to it. They contain password hashes, but no sessions.
 *
 * Works with the files only, as a backup replaces the database before anything connects to it: [prepareRestore]
 * writes a checked copy next to the database, and [restorePrepared] uses it when the server starts.
 */
@SingleIn(ServerScope::class)
@Inject
class DatabaseBackups(
    private val config: AnyStreamConfig,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val database = Path(config.databaseUrl.removePrefix("jdbc:sqlite:")).toAbsolutePath()
    private val folder = database.resolveSibling(FOLDER)

    /** Begins the names of all backups, as databases next to each other share the folder. */
    private val label = database.name.removeSuffix(".$EXTENSION")
    private val namePattern = Regex("${Regex.escape(label)}_(.+)_([a-z-]+)\\.$EXTENSION")

    /** Users can also put a backup here when the server doesn't start, see the docs. */
    private val prepared = database.withSuffix(".restore")
    private val unfinished = database.withSuffix(".restore-unfinished")

    /**
     * Exists from the backup before an update until that is done. Contains the name of the backup, and what
     * [readState] returned after the update failed.
     */
    private val updating = database.withSuffix(".updating")
    private val mutex = Mutex()

    @Volatile
    private var preparedName: String? = null

    @Volatile
    private var lastRestore: RestoreResult? = null

    suspend fun get(): BackupsResponse =
        withContext(Dispatchers.IO) {
            BackupsResponse(
                backups = list(),
                folder = folder.toString(),
                preparedRestore = if (prepared.exists()) preparedName ?: prepared.name else null,
                lastRestore = lastRestore,
            )
        }

    /** The time of the newest backup that was made automatically, without those from when the clock was wrong. */
    suspend fun findLastScheduled(): Instant? =
        withContext(Dispatchers.IO) {
            val now = Clock.System.now()
            list().firstOrNull { it.reason == BackupReason.SCHEDULED && it.createdAt <= now }?.createdAt
        }

    /** @param kept how many backups with the same reason remain, at least this one. */
    suspend fun create(
        reason: BackupReason,
        kept: Int = Int.MAX_VALUE,
    ): DatabaseBackup = locked { save(reason).also { prune(reason, kept, except = it.name) } }

    suspend fun find(name: String): Path? = withContext(Dispatchers.IO) { findFile(name) }

    /** Returns false when there is no such backup. */
    suspend fun delete(name: String): Boolean = locked { findFile(name)?.deleteIfExists() == true }

    /**
     * Prepares the backup to replace the database when the server starts the next time.
     * Returns false when there is no such backup.
     *
     * @throws UnusableDatabaseException when it can't be used.
     */
    suspend fun prepareRestore(name: String): Boolean =
        locked {
            val backup = findFile(name) ?: return@locked false
            requireSpace(database.parent, backup.fileSize())
            copyAndUpdateDatabase(backup, unfinished)
            unfinished.moveTo(prepared, ATOMIC_MOVE, REPLACE_EXISTING)
            preparedName = name
            true
        }

    suspend fun cancelRestore() =
        locked {
            deleteDatabase(prepared)
            preparedName = null
        }

    /** Must run before anything connects to the database, which stays as it is when the backup can't be used. */
    fun restorePrepared() {
        if (!prepared.exists()) return
        lastRestore = try {
            // Checked again, as a user can have put it there, and updated in case the server was.
            copyAndUpdateDatabase(prepared, unfinished)
            // Before it's used, so that nothing starts when the server is stopped in between.
            pauseDownloads(unfinished, Clock.System.now())
            // This file becomes the database, so it can't be left behind and restored again with the next start.
            DATABASE_LOG_SUFFIXES.forEach { prepared.withSuffix(it).deleteIfExists() }
            unfinished.moveTo(prepared, ATOMIC_MOVE, REPLACE_EXISTING)
            replaceDatabase()
            logger.info("Restored the database from a backup")
            RestoreResult()
        } catch (e: Exception) {
            deleteDatabase(unfinished)
            // A new database would belong to the first person who signs up.
            if (!database.exists()) throw e
            logger.error("Failed to restore the database, the server continues with the one from before", e)
            // Not tried again with every start.
            ignoreFailure { prepared.moveTo(database.withSuffix(".restore-failed"), overwrite = true) }
            RestoreResult(problem = e.message ?: e.toString())
        }
    }

    /**
     * Runs [migrate], after saving the database when it was created by an older version.
     *
     * @throws IOException when it can't be saved. Only the migration that fails is undone, not those before it, so
     * there would be no way back.
     */
    fun update(migrate: () -> Boolean): Boolean {
        // Looking for migrations can already change the files.
        val state = readState()
        if (database.exists() && hasPendingMigrations(config.databaseUrl)) saveBeforeUpdate(state)
        val isUpdated = migrate()
        if (isUpdated) {
            if (updating.deleteIfExists()) prune(BackupReason.BEFORE_UPDATE, KEPT_AUTOMATIC)
        } else {
            findBeforeUpdate()?.let { updating.writeText("${it.name}\n${readState()}") }
        }
        return isUpdated
    }

    /** The backup from before an update that isn't done, null when there is none. */
    fun findBeforeUpdate(): Path? = if (updating.exists()) updating.readLines().firstOrNull()?.let(::findFile) else null

    /**
     * A server that fails to update is often started again and again. The backup from before the first attempt must
     * survive that, as others can already contain a part of the update. Another one is only necessary when the version
     * from before was used in between.
     */
    private fun saveBeforeUpdate(state: String) {
        if (findBeforeUpdate() != null) {
            val failedState = updating.readLines().getOrNull(1)
            val age = Clock.System.now() - updating.getLastModifiedTime().toInstant().toKotlinInstant()
            // There is no state when the process was killed during the update.
            val isUnused = if (failedState == null) age < 1.days else failedState == state
            if (isUnused) return
        }
        val backup = try {
            save(BackupReason.BEFORE_UPDATE)
        } catch (e: Exception) {
            throw IOException(
                "The database needs an update, but it couldn't be backed up to $folder first. Nothing was changed, " +
                    "so the previous version of AnyStream still works. Cause: $e",
                e,
            )
        }
        updating.writeText(backup.name)
        logger.info("Saved the database as {} before it is updated", backup.name)
    }

    /** Changes whenever the database does. The newest changes can be in the log only. */
    private fun readState(): String =
        listOf(database, database.withSuffix("-wal"))
            .filter { it.exists() }
            .joinToString { "${it.fileSize()} ${it.getLastModifiedTime().toMillis()}" }

    /** For everything that changes files. */
    private suspend fun <T> locked(block: () -> T): T = mutex.withLock { withContext(Dispatchers.IO) { block() } }

    /** Moves the [prepared] file to the place of the database, which is saved before. */
    private fun replaceDatabase() {
        val isMerged = database.exists() && try {
            val backup = save(BackupReason.BEFORE_RESTORE)
            prune(BackupReason.BEFORE_RESTORE, KEPT_AUTOMATIC, except = backup.name)
            if (!mergeDatabaseLog(database)) throw IOException("Another program is using the database.")
            true
        } catch (e: UnusableDatabaseException) {
            logger.warn("The database can't be saved before it is replaced", e)
            false
        }
        if (!isMerged) keepUnreadable()
        prepared.moveTo(database, ATOMIC_MOVE, REPLACE_EXISTING)
    }

    /** Files that belong to the old database would damage the new one. */
    private fun keepUnreadable() {
        val target = database.withSuffix(".damaged-${NAME_TIME.format(LocalDateTime.now(ZoneOffset.UTC))}")
        (DATABASE_LOG_SUFFIXES + "").forEach { suffix ->
            val file = database.withSuffix(suffix)
            if (file.exists()) file.moveTo(target.withSuffix(suffix))
        }
    }

    private fun save(reason: BackupReason): DatabaseBackup {
        folder.createDirectories()
        val file = folder.resolve("$label.unfinished")
        requireSpace(folder, database.fileSize())
        copyDatabase(database, file)
        val target = generateSequence(Clock.System.now()) { it + 1.seconds }
            .map { folder.resolve(backupName(it, reason)) }
            .first { !it.exists() }
        file.moveTo(target, ATOMIC_MOVE)
        return target.toBackup() ?: throw IOException("The backup $target no longer exists.")
    }

    /** @param except the one that was just made. With a wrong clock it can seem to be the oldest. */
    private fun prune(
        reason: BackupReason,
        kept: Int,
        except: String? = null,
    ) {
        val others = list().filter { it.reason == reason && it.name != except }
        others.drop(if (except == null) kept else (kept - 1).coerceAtLeast(0)).forEach { backup ->
            runCatching { folder.resolve(backup.name).deleteIfExists() }
                .onFailure { logger.warn("Failed to delete the old backup {}", backup.name, it) }
        }
    }

    /** SQLite needs some more space for changes. */
    private fun requireSpace(
        folder: Path,
        size: Long,
    ) {
        if (folder.fileStore().usableSpace < size * 5 / 4) throw IOException("There isn't enough free space in $folder.")
    }

    private fun list(): List<DatabaseBackup> =
        files().mapNotNull { it.toBackup() }.sortedWith(
            compareByDescending(DatabaseBackup::createdAt).thenByDescending(DatabaseBackup::name),
        )

    /** Only finds what is in the folder, whatever the name contains. */
    private fun findFile(name: String): Path? = files().firstOrNull { it.name == name }

    private fun files(): List<Path> =
        if (folder.isDirectory()) folder.listDirectoryEntries("*.$EXTENSION").filter { it.isRegularFile() } else emptyList()

    private fun backupName(
        time: Instant,
        reason: BackupReason,
    ) = "${label}_${NAME_TIME.withZone(ZoneOffset.UTC).format(time.toJavaInstant())}_${reason.fileLabel()}.$EXTENSION"

    /** Without a reason when it isn't from this database. Returns null when somebody deleted the file. */
    private fun Path.toBackup(): DatabaseBackup? {
        val (time, reason) = namePattern.matchEntire(name)?.destructured ?: return toBackup(null, null)
        val createdAt = try {
            LocalDateTime.parse(time, NAME_TIME).toInstant(ZoneOffset.UTC).toKotlinInstant()
        } catch (_: DateTimeParseException) {
            null
        }
        return toBackup(createdAt, BackupReason.entries.firstOrNull { createdAt != null && it.fileLabel() == reason })
    }
}

private fun BackupReason.fileLabel() = name.lowercase().replace('_', '-')

private fun Path.toBackup(
    createdAt: Instant?,
    reason: BackupReason?,
): DatabaseBackup? =
    try {
        DatabaseBackup(name, createdAt ?: getLastModifiedTime().toInstant().toKotlinInstant(), fileSize(), reason)
    } catch (_: NoSuchFileException) {
        null
    }
