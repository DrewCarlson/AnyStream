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
package anystream.service.stream

import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.moveTo
import kotlin.io.path.name
import kotlin.time.Duration.Companion.seconds

class ProcessRegistryTest :
    FunSpec({
        /** A paused process whose parent has ended. */
        fun startOrphan(): ProcessHandle {
            val command = "sleep 60 > /dev/null 2>&1 & kill -STOP \$!; echo \$!"
            val shell = ProcessBuilder("sh", "-c", command).start()
            val pid = shell.inputStream
                .bufferedReader()
                .readLine()
                .toLong()
            shell.waitFor() shouldBe 0
            return ProcessHandle.of(pid).get()
        }

        suspend fun withProcess(
            process: ProcessHandle,
            block: suspend (directory: Path, registry: ProcessRegistry) -> Unit,
        ) {
            val directory = tempdir().toPath().resolve("processes")
            try {
                block(directory, ProcessRegistry(directory).apply { add(process) })
            } finally {
                process.destroyForcibly()
            }
        }

        test("a paused process of an earlier server is ended") {
            val orphan = startOrphan()
            withProcess(orphan) { directory, _ ->
                directory.listDirectoryEntries() shouldHaveSize 1
                ProcessRegistry(directory).killOrphans()
                eventually(5.seconds) { orphan.isAlive shouldBe false }
                directory.listDirectoryEntries().shouldBeEmpty()
            }
        }

        test("another process that got the same id is not touched") {
            val other = startOrphan()
            withProcess(other) { directory, registry ->
                val file = directory.listDirectoryEntries().single()
                val (pid, start, server) = file.name.split('-').map(String::toLong)
                file.moveTo(file.resolveSibling("$pid-${start - 1}-$server"))
                registry.killOrphans()
                other.isAlive shouldBe true
                directory.listDirectoryEntries().shouldBeEmpty()
            }
        }

        test("a process of a running server is kept until it ends") {
            val process = ProcessBuilder("sleep", "60").start().toHandle()
            withProcess(process) { directory, _ ->
                ProcessRegistry(directory).killOrphans()
                process.isAlive shouldBe true
                directory.listDirectoryEntries() shouldHaveSize 1
                process.destroyForcibly()
                eventually(5.seconds) { directory.listDirectoryEntries().shouldBeEmpty() }
            }
        }
    })
