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
import anystream.db.deleteDatabase
import anystream.db.runMigrations
import anystream.db.withSuffix
import anystream.models.api.BackupReason
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.mockk.every
import io.mockk.mockkStatic
import org.flywaydb.core.Flyway
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.sql.Connection
import java.sql.DriverManager
import kotlin.io.path.copyTo
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.setPosixFilePermissions
import kotlin.io.path.writeText

private const val SESSION = "0123456789abcdef0123456789abcdef0123456789abcdef01234567"

class DatabaseBackupsTest :
    FunSpec({
        lateinit var root: Path
        lateinit var database: Path
        lateinit var folder: Path

        beforeTest {
            root = Files.createTempDirectory("anystream-backups")
            database = root.resolve("anystream.db")
            folder = root.resolve("backups")
        }
        afterTest { root.deleteRecursively() }

        /** Like a server that starts, which knows nothing from before. */
        fun start() = DatabaseBackups(AnyStreamConfig(databaseUrl = "jdbc:sqlite:$database"))

        fun DatabaseBackups.startServer() {
            restorePrepared()
            check(update { runMigrations("jdbc:sqlite:$database") })
        }

        fun addUser(name: String) =
            open(database).use {
                it.run("PRAGMA journal_mode = WAL")
                it.run(
                    "INSERT INTO user (id, username, display_name, created_at, updated_at, auth_source) " +
                        "VALUES ('$name', '$name', '', '', '', 'INTERNAL')",
                )
            }

        fun users(file: Path = database) = open(file).use { it.read("SELECT id FROM user ORDER BY id") }

        /** Like after an update from this version, which didn't change anything yet. */
        fun setVersion(version: Int) =
            open(database).use { it.run("DELETE FROM flyway_schema_history WHERE CAST(version AS INTEGER) > $version") }

        fun migrateTo(version: String) =
            Flyway
                .configure()
                .dataSource("jdbc:sqlite:$database", null, null)
                .target(version)
                .load()
                .migrate()

        test("a new server has nothing to save") {
            start().run {
                startServer()
                get().run {
                    backups.shouldBeEmpty()
                    lastRestore.shouldBeNull()
                    preparedRestore.shouldBeNull()
                }
            }
        }

        test("a backup replaces the database at the next start, and everybody is signed out") {
            val server = start().apply { startServer() }
            addUser("early")
            open(database).use { it.run("INSERT INTO session VALUES ('$SESSION', '{}', 'early', 'x', null, null, '', null)") }
            val backup = server.create(BackupReason.MANUAL)
            addUser("late")

            server.prepareRestore("unknown.db") shouldBe false
            server.prepareRestore(backup.name) shouldBe true
            server.get().preparedRestore shouldBe backup.name
            // It goes on until then.
            addUser("later")
            users() shouldBe listOf("early", "late", "later")

            // The process ended without closing the database, so its newest rows are only in the log.
            val crashed = root.resolve("crashed").createDirectories()
            open(database).use { connection ->
                connection.run("PRAGMA wal_autocheckpoint = 0")
                connection.run("UPDATE user SET display_name = 'only in the log'")
                (DATABASE_LOG_SUFFIXES + "")
                    .map(
                        database::withSuffix,
                    ).filter { it.exists() }
                    .forEach { it.copyTo(crashed.resolve(it.name)) }
            }
            crashed.resolve("anystream.db-wal").exists() shouldBe true
            crashed.listDirectoryEntries().forEach { it.copyTo(root.resolve(it.name), overwrite = true) }

            val restarted = start().apply { startServer() }
            users() shouldBe listOf("early")
            open(database).use { it.read("SELECT count(*) FROM session") } shouldBe listOf("0")
            restarted.get().run {
                preparedRestore.shouldBeNull()
                lastRestore.shouldNotBeNull().problem.shouldBeNull()
                val before = backups.single { it.reason == BackupReason.BEFORE_RESTORE }
                val file = folder.resolve(before.name)
                users(file) shouldBe listOf("early", "late", "later")
                open(file).use { it.read("SELECT DISTINCT display_name FROM user") } shouldBe listOf("only in the log")
                (SESSION in file.readBytes().toString(Charsets.ISO_8859_1)) shouldBe false
            }
            // Only once.
            addUser("new")
            start()
                .apply { startServer() }
                .get()
                .lastRestore
                .shouldBeNull()
            users() shouldBe listOf("early", "new")
        }

        test("a backup is restored only once, also when its file can't be deleted") {
            val server = start().apply { startServer() }
            addUser("early")
            val backup = server.create(BackupReason.MANUAL)
            server.prepareRestore(backup.name) shouldBe true
            mockkStatic("anystream.db.DatabaseFilesKt") {
                every { deleteDatabase(match { it.name.endsWith(".restore") }) } throws IOException("busy")
                start().startServer()
            }
            root.listDirectoryEntries("*.restore*").shouldBeEmpty()
            addUser("late")
            start().startServer()
            users() shouldBe listOf("early", "late")
        }

        test("a backup brings back what users may see, their history and their lists") {
            val server = start().apply { startServer() }
            addUser("user")
            open(database).use {
                it.run("INSERT INTO library (id, name, media_kind) VALUES ('movies', '', 'MOVIE')")
                it.run("INSERT INTO user_access (user_id, max_age, allows_unrated, all_libraries) VALUES ('user', 12, 0, 0)")
                it.run("INSERT INTO user_library (user_id, library_id) VALUES ('user', 'movies')")
                it.run(
                    "INSERT INTO metadata (id, title, media_kind, media_type, created_at, updated_at) " +
                        "VALUES ('movie', '', 'MOVIE', 'MOVIE', '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z')",
                )
                it.run(
                    "INSERT INTO playback_history (user_id, media_link_id, metadata_id, title, started_at, watched_ms, is_complete) " +
                        "VALUES ('user', 'file', 'movie', 'Movie', '2026-01-01T00:00:00Z', 60000, 0)",
                )
                it.run("INSERT INTO user_list (id, user_id, name, created_at) VALUES ('list', 'user', 'Weekend', '2026-01-01T00:00:00Z')")
                it.run("INSERT INTO user_list_item (list_id, metadata_id, position) VALUES ('list', 'movie', 0)")
            }
            val tables = listOf("user_access", "user_library", "playback_history", "user_list", "user_list_item")

            fun sizes() = open(database).use { db -> tables.map { db.read("SELECT count(*) FROM $it").single() } }
            val backup = server.create(BackupReason.MANUAL)
            open(database).use { db -> tables.reversed().forEach { db.run("DELETE FROM $it") } }
            sizes().toSet() shouldBe setOf("0")

            server.prepareRestore(backup.name) shouldBe true
            start().startServer()
            sizes().toSet() shouldBe setOf("1")
            open(database).use { it.read("SELECT max_age FROM user_access") } shouldBe listOf("12")
        }

        test("nothing is downloaded by itself after a backup was restored, until somebody wants that") {
            val server = start().apply { startServer() }
            open(database).use {
                it.run("PRAGMA foreign_keys = OFF")
                it.run("UPDATE automation_state SET mode = 'ON', resume_at = '2026-01-01T00:00:00Z'")
                for ((id, purpose, chosenBy) in listOf(
                    Triple("asked", "WAITING", "SEARCH_NOW"),
                    Triple("waiting", "WAITING", "SERVER"),
                    Triple("used", "USED", "SEARCH_NOW"),
                )) {
                    it.run(
                        "INSERT INTO release_search (id, metadata_id, library_id, version_id, item_ids, keeps_others, searched_at, " +
                            "purpose, chosen_by) VALUES ('$id', 'movie', 'library', '$id', '[]', 0, '2026-01-01T00:00:00Z', " +
                            "'$purpose', '$chosenBy')",
                    )
                    it.run(
                        "INSERT INTO release_search_result (search_id, position, provider_id, protocol, release_key, release_title) " +
                            "VALUES ('$id', 1, 'site', 'TORRENT', 'key', 'Movie')",
                    )
                    it.run(
                        "INSERT INTO wanted_item (version_id, metadata_id, availability_basis, file_state, keeps_file, " +
                            "search_requested_at, search_requested_by, stored_search_id) " +
                            "VALUES ('$id', 'movie', 'NO_DATE', 'NONE', 0, '2026-01-01T00:00:00Z', 'user', '$id')",
                    )
                }
                for ((id, state) in listOf("sending" to "SENDING", "loading" to "DOWNLOADING")) {
                    it.run(
                        "INSERT INTO acquisition (id, protocol, is_borrowed, state, is_superseded, send_count, started_by, " +
                            "keeps_others, release_title, idle_seconds, needs_both_goals, is_stopped, created_at) " +
                            "VALUES ('$id', 'TORRENT', 0, '$state', 0, 0, 'FEED', 0, 'Movie', 0, 0, 0, '2026-01-01T00:00:00Z')",
                    )
                }
            }
            val backup = server.create(BackupReason.MANUAL)
            server.prepareRestore(backup.name) shouldBe true
            start().startServer()
            open(database).use {
                it.read("SELECT mode FROM automation_state") shouldBe listOf("ON")
                it.read("SELECT 1 FROM automation_state WHERE paused_at IS NOT NULL AND resume_at IS NULL").size shouldBe 1
                it.read("SELECT 1 FROM wanted_item WHERE search_requested_at IS NOT NULL").shouldBeEmpty()
                it.read("SELECT stored_search_id FROM wanted_item WHERE stored_search_id IS NOT NULL ORDER BY 1") shouldBe
                    listOf("waiting")
                it.read("SELECT id FROM release_search ORDER BY 1") shouldBe listOf("waiting")
                it.read("SELECT search_id FROM release_search_result ORDER BY 1") shouldBe listOf("waiting")
                it.read("SELECT id || ' ' || state || ' ' || coalesce(reason, '') FROM acquisition ORDER BY 1") shouldBe
                    listOf("loading DOWNLOADING ", "sending NEEDS_ATTENTION BACKUP_RESTORED")
            }
        }

        test("a backup that can't be used changes nothing") {
            val server = start().apply { startServer() }
            addUser("user")
            folder.createDirectories().resolve("copied.db").writeText("no database")
            shouldThrow<UnusableDatabaseException> { server.prepareRestore("copied.db") }
            server.get().preparedRestore.shouldBeNull()
            root.listDirectoryEntries("*.restore*").shouldBeEmpty()

            // Put there by a user, so nobody checked it.
            root.resolve("anystream.db.restore").writeText("no database")
            start().apply { startServer() }.get().run {
                lastRestore
                    .shouldNotBeNull()
                    .problem
                    .shouldNotBeNull()
                preparedRestore.shouldBeNull()
            }
            users() shouldBe listOf("user")
            root.resolve("anystream.db.restore-failed").exists() shouldBe true
            start()
                .apply { startServer() }
                .get()
                .lastRestore
                .shouldBeNull()
        }

        test("a server without a database doesn't start with an unusable backup, as anyone could sign up") {
            root.resolve("anystream.db.restore").writeText("no database")
            shouldThrow<UnusableDatabaseException> { start().restorePrepared() }
            database.exists() shouldBe false
            shouldThrow<UnusableDatabaseException> { start().restorePrepared() }
        }

        test("a backup replaces a damaged database, which is kept") {
            val server = start().apply { startServer() }
            addUser("user")
            val backup = server.create(BackupReason.MANUAL)
            server.prepareRestore(backup.name) shouldBe true
            database.writeText("damaged")
            database.withSuffix("-wal").writeText("damaged log")

            start()
                .apply { startServer() }
                .get()
                .lastRestore
                .shouldNotBeNull()
                .problem
                .shouldBeNull()
            users() shouldBe listOf("user")
            root.listDirectoryEntries("anystream.db.damaged-*").first().readText() shouldBe "damaged"
        }

        test("a restore waits for another server that uses the database") {
            val server = start().apply { startServer() }
            addUser("user")
            val backup = server.create(BackupReason.MANUAL)
            addUser("late")
            server.prepareRestore(backup.name) shouldBe true
            open(database).use { other ->
                other.read("SELECT id FROM user")
                start()
                    .apply { restorePrepared() }
                    .get()
                    .lastRestore
                    .shouldNotBeNull()
                    .problem
                    .shouldNotBeNull()
                other.read("SELECT id FROM user ORDER BY id") shouldBe listOf("late", "user")
            }
            users() shouldBe listOf("late", "user")
        }

        test("a prepared backup can be cancelled") {
            val server = start().apply { startServer() }
            val backup = server.create(BackupReason.MANUAL)
            addUser("late")
            server.prepareRestore(backup.name) shouldBe true
            server.cancelRestore()
            server.get().preparedRestore.shouldBeNull()
            start().startServer()
            users() shouldBe listOf("late")
        }

        test("an update that can't be saved before changes nothing") {
            migrateTo("24")
            folder.createDirectories().setPosixFilePermissions(PosixFilePermissions.fromString("r-xr-xr-x"))
            var isMigrated = false
            val error = shouldThrow<IOException> {
                start().update {
                    isMigrated = true
                    true
                }
            }
            error.message.shouldNotBeNull() shouldContain "$folder"
            error.message.shouldNotBeNull() shouldContain "SQLITE_CANTOPEN"
            isMigrated shouldBe false
            start().findBeforeUpdate().shouldBeNull()

            folder.setPosixFilePermissions(PosixFilePermissions.fromString("rwxr-xr-x"))
            start().run {
                startServer()
                get().backups.single().reason shouldBe BackupReason.BEFORE_UPDATE
            }
        }

        test("only an existing backup is named when an update fails") {
            start().run {
                update { false } shouldBe false
                findBeforeUpdate().shouldBeNull()
            }
            check(runMigrations("jdbc:sqlite:$database"))
            setVersion(23)
            start().run {
                update { false } shouldBe false
                findBeforeUpdate() shouldBe folder.resolve(get().backups.single().name)
                findBeforeUpdate().shouldNotBeNull().deleteExisting()
                findBeforeUpdate().shouldBeNull()
                // It is needed again.
                update { false } shouldBe false
                findBeforeUpdate().shouldNotBeNull()
            }
        }

        test("a database that was used after a failed update is saved again") {
            check(runMigrations("jdbc:sqlite:$database"))
            addUser("early")
            setVersion(23)
            start().update { false } shouldBe false
            val first = start().findBeforeUpdate().shouldNotBeNull()

            addUser("late")
            start().update { false } shouldBe false
            val second = start().findBeforeUpdate().shouldNotBeNull()
            users(first) shouldBe listOf("early")
            users(second) shouldBe listOf("early", "late")

            // The process of the version from before ended without closing the database.
            open(database).use { connection ->
                connection.run("PRAGMA wal_autocheckpoint = 0")
                connection.run("UPDATE user SET display_name = 'only in the log'")
                start().update { false } shouldBe false
            }
            start().get().backups shouldHaveSize 3
            start().update { false } shouldBe false
        }

        test("databases in the same folder don't share their backups") {
            val server = start().apply { startServer() }
            val other = DatabaseBackups(AnyStreamConfig(databaseUrl = "jdbc:sqlite:${root.resolve("anystream_b.db")}"))
            check(other.update { runMigrations("jdbc:sqlite:${root.resolve("anystream_b.db")}") })
            val backup = server.create(BackupReason.SCHEDULED)
            other.findLastScheduled().shouldBeNull()
            val otherBackup = other.create(BackupReason.SCHEDULED, kept = 1)
            server.create(BackupReason.SCHEDULED, kept = 1)

            server.find(backup.name).shouldBeNull()
            other.findLastScheduled() shouldBe otherBackup.createdAt
            server
                .get()
                .backups
                .single { it.name == otherBackup.name }
                .reason
                .shouldBeNull()
        }

        test("an update saves the database before, and restores backups of older versions") {
            migrateTo("24")
            open(database).use {
                it.run(
                    "INSERT INTO user (id, username, display_name, created_at, updated_at, auth_source) VALUES ('old', 'old', '', '', '', 'INTERNAL')",
                )
            }
            val server = start().apply { startServer() }
            val backup = server.get().backups.single()
            backup.reason shouldBe BackupReason.BEFORE_UPDATE
            open(folder.resolve(backup.name)).use { copy ->
                copy.read("SELECT max(CAST(version AS INTEGER)) FROM flyway_schema_history") shouldBe listOf("24")
                copy.read("SELECT id FROM user") shouldBe listOf("old")
            }
            start().startServer()
            server.get().backups shouldHaveSize 1

            addUser("late")
            server.prepareRestore(backup.name) shouldBe true
            start().startServer()
            users() shouldBe listOf("old")
            open(database).use {
                it.read("SELECT count(*) FROM setting WHERE key LIKE 'backups.%'") shouldBe listOf("2")
                it.read("SELECT (SELECT count(*) FROM playback_history) + (SELECT count(*) FROM user_list)") shouldBe listOf("0")
            }
        }

        test("the backup from before an update survives a server that starts and fails again and again") {
            check(runMigrations("jdbc:sqlite:$database"))
            addUser("user")
            setVersion(23)
            repeat(5) {
                start().update {
                    // The first migration worked.
                    if (it == 0) open(database).use { db -> db.run("UPDATE user SET display_name = 'changed'") }
                    false
                } shouldBe false
            }
            val backup = start().get().backups.single()
            open(folder.resolve(backup.name)).use { it.read("SELECT display_name FROM user") } shouldBe listOf("")

            start().update { true } shouldBe true
            repeat(4) { start().update { true } shouldBe true }
            start().get().backups.filter { it.reason == BackupReason.BEFORE_UPDATE } shouldHaveSize 3
            root.listDirectoryEntries("*.updating").shouldBeEmpty()
        }

        test("only the oldest automatic backups are deleted") {
            val server = start().apply { startServer() }
            val manual = server.create(BackupReason.MANUAL)

            fun name(year: Int) = "anystream_$year-02-03_04-05-06_scheduled.db"
            (2020..2023).forEach { folder.resolve(name(it)).writeText("") }
            val scheduled = server.create(BackupReason.SCHEDULED, kept = 2)
            folder.resolve("copied.db").writeText("")
            folder.resolve("notes.txt").writeText("")
            server
                .get()
                .backups
                .map { it.name }
                .toSet() shouldBe setOf(scheduled.name, name(2023), manual.name, "copied.db")
            server
                .get()
                .backups
                .single { it.name == "copied.db" }
                .reason
                .shouldBeNull()
            server.findLastScheduled() shouldBe scheduled.createdAt

            // The clock was wrong once.
            folder.resolve(name(9000)).writeText("")
            server.findLastScheduled() shouldBe scheduled.createdAt
            val next = server.create(BackupReason.SCHEDULED, kept = 1)
            server.find(next.name).shouldNotBeNull()
            server.find(name(9000)).shouldBeNull()
        }

        test("only files of the folder are found") {
            val server = start().apply { startServer() }
            val backup = server.create(BackupReason.MANUAL)
            listOf("../anystream.db", "$folder/${backup.name}", "", ".", "x/../${backup.name}").forEach {
                server.find(it).shouldBeNull()
                server.delete(it) shouldBe false
                server.prepareRestore(it) shouldBe false
            }
            database.exists() shouldBe true
            server.find(backup.name) shouldBe folder.resolve(backup.name)
            server.delete(backup.name) shouldBe true
            server.delete(backup.name) shouldBe false
        }

        test("a deleted backup is still restored when it was prepared before") {
            val server = start().apply { startServer() }
            addUser("user")
            val backup = server.create(BackupReason.MANUAL)
            server.prepareRestore(backup.name)
            folder.resolve(backup.name).deleteExisting()
            database.deleteExisting()
            start().startServer()
            users() shouldBe listOf("user")
        }
    })

private fun open(file: Path): Connection = DriverManager.getConnection("jdbc:sqlite:$file")

private fun Connection.run(sql: String) = createStatement().use { it.execute(sql) }

private fun Connection.read(sql: String): List<String> =
    createStatement().use { statement ->
        statement.executeQuery(sql).use { rows -> buildList { while (rows.next()) add(rows.getString(1)) } }
    }
