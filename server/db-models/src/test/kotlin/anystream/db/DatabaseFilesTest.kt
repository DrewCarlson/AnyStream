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

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

private const val INSERT_USER =
    "INSERT INTO user (id, username, display_name, created_at, updated_at, auth_source) VALUES (?, ?, '', '', '', 'INTERNAL')"

class DatabaseFilesTest :
    FunSpec({
        val folder by lazy { tempdir().toPath() }
        var count = 0

        fun nextFile(): Path = folder.resolve("${++count}.db")

        fun createDatabase(): Path = nextFile().also { check(runMigrations("jdbc:sqlite:$it")) }

        test("a copy is consistent and complete while the database is written") {
            val source = createDatabase()
            val written = AtomicInteger()
            val isDone = AtomicBoolean()
            val writer = thread {
                open(source).use { connection ->
                    connection.run("PRAGMA journal_mode = WAL")
                    connection.autoCommit = false
                    // Both rows of a transaction or none.
                    while (!isDone.get()) {
                        val id = written.incrementAndGet()
                        listOf("a$id", "b$id").forEach { connection.run(INSERT_USER, it, it) }
                        connection.commit()
                    }
                }
            }
            try {
                while (written.get() < 200) Thread.sleep(5)
                repeat(5) {
                    val before = written.get() - 1
                    val target = nextFile()
                    copyDatabase(source, target)
                    open(target).use { copy ->
                        val ids = copy.read("SELECT id FROM user")
                        val pairs = ids.groupBy { it.drop(1) }
                        pairs.values.filter { it.size != 2 }.shouldBeEmpty()
                        (pairs.size >= before) shouldBe true
                        copy.read("PRAGMA journal_mode").single() shouldBe "delete"
                    }
                    folder.listDirectoryEntries("${target.name}-*").shouldBeEmpty()
                }
            } finally {
                isDone.set(true)
                writer.join()
            }
        }

        test("a copy contains no session, also not in unused parts of the file") {
            val source = createDatabase()
            val sessions = List(400) { "%056x".format(it * 7919L) }
            open(source).use { connection ->
                connection.run(INSERT_USER, "user", "user")
                // Moves every session to other pages, like a migration does.
                sessions.forEach {
                    connection.run(
                        "INSERT INTO session VALUES (?, '{}', 'user', ?, null, null, '', null)",
                        it,
                        it.drop(20),
                    )
                }
                connection.run("CREATE TABLE other AS SELECT * FROM session")
                connection.run("DROP TABLE other")
            }
            sessions.count { it in source.text() } shouldBe sessions.size
            val target = nextFile()
            copyDatabase(source, target)
            sessions.count { it in target.text() } shouldBe 0
            open(target).use { it.read("SELECT count(*) FROM user").single() shouldBe "1" }
            open(source).use { it.read("SELECT count(*) FROM session").single() shouldBe "400" }
        }

        test("text is erased where the file is read in parts") {
            val file = nextFile()
            val text = "0123456789abcdef".repeat(4)
            val size = 1 shl 20
            val content = ByteArray(size * 2 + 100) { 'x'.code.toByte() }
            val positions = listOf(0, size - 30, size, size * 2 - 64, content.size - 64)
            val all = positions - size
            all.forEach { text.encodeToByteArray().copyInto(content, it) }
            // Longer than the text itself.
            content[size + 100] = 'f'.code.toByte()
            text.encodeToByteArray().copyInto(content, size + 101)
            file.writeBytes(content)
            eraseText(file, listOf(text, "short"))
            (text in file.text()) shouldBe false
            file.fileSize() shouldBe content.size
            file.readBytes().count { it == 0.toByte() } shouldBe (all.size + 1) * text.length
        }

        test("people are still found by name after they were deleted and copied") {
            val source = createDatabase()
            open(source).use { connection ->
                listOf("first", "second", "third").forEach {
                    connection.run("INSERT INTO tag (id, name, type) VALUES (?, ?, 'PERSON')", it, "Person $it")
                }
                connection.run("DELETE FROM tag WHERE id = 'first'")
            }
            val target = nextFile()
            copyDatabase(source, target)
            open(target).use { copy ->
                copy.run("UPDATE tag SET name = 'Renamed' WHERE id = 'third'")
                copy.read("SELECT id FROM searchable_person WHERE searchable_person MATCH 'renamed'") shouldContainExactly listOf("third")
                copy.read("SELECT id FROM searchable_person WHERE searchable_person MATCH 'second'") shouldContainExactly listOf("second")
            }
        }

        test("damaged and foreign files are refused and leave nothing behind") {
            val noDatabase = nextFile().also { it.writeText("no database".repeat(1000)) }
            val foreign = nextFile().also { file -> open(file).use { it.run("CREATE TABLE session (id TEXT)") } }
            val empty = nextFile().also { it.writeText("") }
            val damaged = createDatabase().also { file ->
                val bytes = file.readBytes()
                bytes.fill(0x55, bytes.size / 4, bytes.size / 2)
                file.writeBytes(bytes)
            }
            val cut = createDatabase().also { it.writeBytes(it.readBytes().copyOf(20_000)) }
            listOf(noDatabase, foreign, empty, damaged, cut).forEach { file ->
                val target = nextFile()
                shouldThrow<UnusableDatabaseException> { copyAndUpdateDatabase(file, target) }
                target.exists() shouldBe false
            }
            val missing = nextFile()
            shouldThrow<NoSuchFileException> { copyDatabase(missing, nextFile()) }
            missing.exists() shouldBe false
        }

        test("a database of a newer version is refused") {
            val source = createDatabase()
            open(source).use {
                it.run(
                    "INSERT INTO flyway_schema_history SELECT 999, '999', 'later', 'SQL', 'V999__later.sql', 1, '', installed_on, 1, 1 FROM flyway_schema_history LIMIT 1",
                )
            }
            shouldThrow<UnusableDatabaseException> { copyAndUpdateDatabase(source, nextFile()) }.message.orEmpty() shouldContain "newer"
        }

        test("the log is only merged when nobody else uses the database") {
            val source = createDatabase()
            open(source).use { connection ->
                connection.run("PRAGMA journal_mode = WAL")
                connection.run(INSERT_USER, "user", "user")
                runCatching { mergeDatabaseLog(source) }.getOrDefault(false) shouldBe false
            }
            mergeDatabaseLog(source) shouldBe true
        }
    })

private fun open(file: Path): Connection = DriverManager.getConnection("jdbc:sqlite:$file")

private fun Path.text() = readBytes().toString(Charsets.ISO_8859_1)

private fun Connection.run(
    sql: String,
    vararg values: String,
) {
    prepareStatement(sql).use { statement ->
        values.forEachIndexed { index, value -> statement.setString(index + 1, value) }
        statement.execute()
    }
}

private fun Connection.read(sql: String): List<String> =
    createStatement().use { statement ->
        statement.executeQuery(sql).use { rows -> buildList { while (rows.next()) add(rows.getString(1)) } }
    }
