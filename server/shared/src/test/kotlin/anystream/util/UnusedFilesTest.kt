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
package anystream.util

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.sync.Mutex
import java.io.IOException
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.io.path.createDirectories
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeText
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

class UnusedFilesTest :
    FunSpec({
        val mutex = Mutex()

        fun Path.addFile(
            name: String,
            age: Duration = 2.days,
        ): Path =
            resolve(name).apply {
                parent.createDirectories()
                writeText("12345")
                setLastModifiedTime(FileTime.fromMillis((Clock.System.now() - age).toEpochMilliseconds()))
            }

        suspend fun Path.removeUnused(
            allowsMany: Boolean = false,
            findUsed: suspend (List<String>) -> Set<String>,
        ): RemovedFiles =
            removeUnusedFiles(
                stored = listFolders().asSequence().map { StoredFiles(it.name, it, it.listFiles()) },
                olderThan = Clock.System.now() - 1.days,
                allowsMany = allowsMany,
                mutex = { mutex },
                findUsed = findUsed,
            )

        test("only old files that aren't used are deleted, with their folder") {
            val root = tempdir().toPath()
            val unused = root.addFile("unused/a")
            root.addFile("unused/b")
            val used = root.addFile("used/a")
            val recent = root.addFile("recent/a", age = 1.hours)
            root.removeUnused { setOf("used") } shouldBe RemovedFiles(2, 10)
            unused.parent.exists() shouldBe false
            used.exists() shouldBe true
            recent.exists() shouldBe true
        }

        test("files that are used in the meantime stay") {
            val root = tempdir().toPath()
            val file = root.addFile("a/a")
            var calls = 0
            root.removeUnused { if (calls++ == 0) emptySet() else it.toSet() } shouldBe RemovedFiles()
            file.exists() shouldBe true
        }

        test("nothing is deleted when the database can't be read") {
            val root = tempdir().toPath()
            // More than what is looked up at once.
            repeat(600) { root.addFile("$it/a") }
            var calls = 0
            shouldThrow<IOException> {
                root.removeUnused(allowsMany = true) { if (calls++ == 0) emptySet() else throw IOException("Broken") }
            }
            root.listDirectoryEntries().size shouldBe 600
        }

        test("most of many files are only deleted when that is allowed") {
            val root = tempdir().toPath()
            repeat(100) { root.addFile("$it/a") }
            val used = (0..<40).map { "$it" }.toSet()
            shouldThrow<TooManyUnusedFilesException> { root.removeUnused { used } }.unused shouldBe 60
            root.listDirectoryEntries().size shouldBe 100
            root.removeUnused(allowsMany = true) { used }.count shouldBe 60
            root.listDirectoryEntries().map { it.name }.toSet() shouldBe used
        }

        test("links aren't followed") {
            val root = tempdir().toPath()
            val outside = tempdir().toPath().addFile("a/a")
            root.resolve("link").createSymbolicLinkPointingTo(outside.parent)
            root.resolve("folder").createDirectories()
            root.resolve("folder/link").createSymbolicLinkPointingTo(outside)
            root.listFolders().map { it.name } shouldBe listOf("folder")
            root.resolve("folder").listFiles().shouldBeEmpty()
            root.resolve("link").listFiles().shouldBeEmpty()
            root.removeUnused { emptySet() } shouldBe RemovedFiles()
            outside.exists() shouldBe true
        }
    })
