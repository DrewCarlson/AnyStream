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
package anystream.db

import anystream.db.converter.toDatabaseText
import org.sqlite.SQLiteConfig
import org.sqlite.SQLiteConnection
import org.sqlite.SQLiteErrorCode
import org.sqlite.SQLiteException
import org.sqlite.core.DB
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.sql.Connection
import java.sql.DriverManager
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.pathString
import kotlin.time.Instant

private const val BUSY_TIMEOUT_MS = 10_000
private const val BUSY_PAUSE_MS = 100
private const val BUSY_RETRIES = 100

/** In one step, as the copy would start again after every write in between. It doesn't block anyone in WAL mode. */
private const val ALL_PAGES = -1
private const val ERASE_BUFFER_SIZE = 1 shl 20

/** What SQLite keeps next to a database. */
val DATABASE_LOG_SUFFIXES = listOf("-wal", "-shm", "-journal")

/** The file isn't a database that this version of the server can use. The message is meant for users. */
class UnusableDatabaseException(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

/**
 * Copies the database [source], which can be in use, to the single file [target] without any sessions.
 * The rows keep their ids, unlike with `VACUUM INTO`. The searches for titles and people depend on that.
 *
 * @throws UnusableDatabaseException when the copy is damaged or not from this application.
 */
fun copyDatabase(
    source: Path,
    target: Path,
) {
    // SQLite would create it.
    if (!source.exists()) throw NoSuchFileException(source.pathString)
    deleteDatabase(target)
    try {
        connect(source).use { connection ->
            val database = connection.unwrap(SQLiteConnection::class.java).database
            val code = database.backup("main", target.pathString, null, BUSY_PAUSE_MS, BUSY_RETRIES, ALL_PAGES)
            if (code != SQLiteErrorCode.SQLITE_OK.code) throw DB.newSQLException(code, "The copy failed")
        }
        val sessions = connect(target).use { connection ->
            connection.query("PRAGMA journal_mode = DELETE")
            if (connection.query("SELECT 1 FROM sqlite_schema WHERE name = 'session'").isEmpty()) {
                throw UnusableDatabaseException("This file isn't an AnyStream database.")
            }
            connection.query("PRAGMA secure_delete = ON")
            connection.query("SELECT id FROM session").also {
                connection.createStatement().use { statement -> statement.executeUpdate("DELETE FROM session") }
            }
        }
        eraseText(target, sessions)
        val problem = connect(target).use { it.query("PRAGMA integrity_check(1)").single() }
        if (problem != "ok") throw UnusableDatabaseException("The database is damaged: $problem")
    } catch (e: Throwable) {
        deleteDatabase(target)
        throw if (e is SQLiteException && e.isDamage) UnusableDatabaseException("The database is damaged: ${e.message}", e) else e
    }
}

private val SQLiteException.isDamage: Boolean
    get() = resultCode.code and 0xff in setOf(SQLiteErrorCode.SQLITE_CORRUPT.code, SQLiteErrorCode.SQLITE_NOTADB.code)

/**
 * Copies [source] to [target] like [copyDatabase], and updates the copy to the current version.
 *
 * @throws UnusableDatabaseException when that isn't possible.
 */
fun copyAndUpdateDatabase(
    source: Path,
    target: Path,
) {
    copyDatabase(source, target)
    val url = databaseUrl(target)
    try {
        if (isWithoutMigrations(url)) throw UnusableDatabaseException("This file isn't an AnyStream database.")
        if (hasUnknownMigrations(url)) {
            throw UnusableDatabaseException("The backup is from a newer version of AnyStream. Update the server first.")
        }
        if (!runMigrations(url)) throw UnusableDatabaseException("Couldn't update the backup to this version of AnyStream.")
    } catch (e: Throwable) {
        deleteDatabase(target)
        throw e
    }
}

/**
 * Pauses automatic downloads in a [database] of the present version that nothing uses, and forgets the searches that people have
 * asked for, also the other releases for downloads that fail. Downloads that aren't in their client yet wait for a person. What was
 * downloaded or deleted since it was saved isn't known there, so all of it could be downloaded again.
 */
fun pauseDownloads(
    database: Path,
    now: Instant,
) {
    connect(database).use { connection ->
        connection.autoCommit = false
        connection.createStatement().use { statement ->
            statement.executeUpdate(
                "UPDATE automation_state SET paused_at = '${now.toDatabaseText()}', resume_at = NULL, paused_by = NULL WHERE mode = 'ON'",
            )
            statement.executeUpdate("UPDATE wanted_item SET search_requested_at = NULL, search_requested_by = NULL")
            // The foreign keys aren't enforced here.
            val isForgotten = "purpose = 'USED' OR (purpose = 'WAITING' AND chosen_by = 'SEARCH_NOW')"
            val forgotten = "SELECT id FROM release_search WHERE $isForgotten"
            statement.executeUpdate("UPDATE wanted_item SET stored_search_id = NULL WHERE stored_search_id IN ($forgotten)")
            statement.executeUpdate("DELETE FROM release_search_result WHERE search_id IN ($forgotten)")
            statement.executeUpdate("DELETE FROM release_search WHERE $isForgotten")
            statement.executeUpdate(
                "UPDATE acquisition SET state = 'NEEDS_ATTENTION', reason = 'BACKUP_RESTORED', waiting_reason = NULL, " +
                    "waiting_at = NULL WHERE state = 'SENDING'",
            )
        }
        connection.commit()
    }
}

/**
 * Moves everything from the write-ahead log into the [database] file, so it can be replaced.
 * Returns false when something else still uses the database.
 *
 * @throws UnusableDatabaseException when it is damaged.
 */
fun mergeDatabaseLog(database: Path): Boolean =
    try {
        connect(database).use { it.query("PRAGMA journal_mode = DELETE") } == listOf("delete")
    } catch (e: SQLiteException) {
        throw if (e.isDamage) UnusableDatabaseException("The database is damaged: ${e.message}", e) else e
    }

fun deleteDatabase(database: Path) {
    database.deleteIfExists()
    DATABASE_LOG_SUFFIXES.forEach { database.withSuffix(it).deleteIfExists() }
}

fun Path.withSuffix(suffix: String): Path = resolveSibling("$fileName$suffix")

private fun databaseUrl(database: Path) = "jdbc:sqlite:${database.pathString}"

private fun connect(database: Path): Connection =
    DriverManager.getConnection(
        databaseUrl(database),
        SQLiteConfig().apply { busyTimeout = BUSY_TIMEOUT_MS }.toProperties(),
    )

/** The first column of all rows. */
private fun Connection.query(sql: String): List<String> =
    createStatement().use { statement ->
        statement.executeQuery(sql).use { rows ->
            buildList { while (rows.next()) add(rows.getString(1)) }
        }
    }

/**
 * Overwrites every occurrence of [texts] in [file]. SQLite only erases what it deletes now, but not
 * the copies of a row that were left in unused parts of the file when it was moved or changed before.
 */
internal fun eraseText(
    file: Path,
    texts: List<String>,
) {
    val byLength = texts.filter(String::isNotEmpty).groupBy(String::length).mapValues { (_, values) -> values.toHashSet() }
    val longest = byLength.keys.maxOrNull() ?: return
    // Most of the file is skipped by looking at the characters first.
    val isUsed = BooleanArray(256).also { used -> texts.forEach { text -> text.forEach { used[it.code and 0xff] = true } } }
    FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE).use { channel ->
        val buffer = ByteBuffer.allocate(ERASE_BUFFER_SIZE + longest)
        var position = 0L
        while (position < channel.size()) {
            buffer.clear()
            while (buffer.hasRemaining() && channel.read(buffer, position + buffer.position()) > 0) {}
            val bytes = buffer.array()
            val size = buffer.position()
            var start = 0
            for (end in 0..size) {
                if (end < size && isUsed[bytes[end].toInt() and 0xff]) continue
                for ((length, values) in byLength) {
                    for (index in start..end - length) {
                        if (String(bytes, index, length, Charsets.ISO_8859_1) !in values) continue
                        channel.write(ByteBuffer.allocate(length), position + index)
                    }
                }
                start = end + 1
            }
            position += ERASE_BUFFER_SIZE
        }
    }
}
