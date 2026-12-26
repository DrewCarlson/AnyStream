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

import anystream.util.ignoreFailure
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.jvm.optionals.getOrNull

/** Remembers running processes in [directory], as paused ones would stay forever after a crash of the server. */
class ProcessRegistry(
    private val directory: Path,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    fun add(process: ProcessHandle) {
        val start = process.startMillis() ?: return
        val file = directory.resolve("${process.pid()}-$start-${ProcessHandle.current().pid()}")
        try {
            directory.createDirectories()
            file.createFile()
        } catch (e: IOException) {
            logger.warn("Failed to remember process {}", process.pid(), e)
        }
        process.onExit().thenRun { ignoreFailure { file.deleteIfExists() } }
    }

    /** End what an earlier server left behind. */
    fun killOrphans() {
        if (!directory.exists()) return
        directory.listDirectoryEntries().forEach { file ->
            val (pid, start, server) = file.name
                .split('-')
                .mapNotNull(String::toLongOrNull)
                .takeIf { it.size == 3 } ?: return@forEach
            // Process ids are reused, but not with the same start time.
            val process = ProcessHandle.of(pid).getOrNull()?.takeIf { it.startMillis() == start }
            // Its server is still running.
            if (process?.parent()?.getOrNull()?.pid() == server) return@forEach
            if (process?.destroyForcibly() == true) logger.info("Ended process {} of an earlier server", pid)
            ignoreFailure { file.deleteIfExists() }
        }
    }

    private fun ProcessHandle.startMillis(): Long? = info().startInstant().getOrNull()?.toEpochMilli()
}
