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
package anystream.plugin.example

import anystream.plugin.api.Notifier
import anystream.plugin.api.PluginLog
import anystream.plugin.api.ScheduledTask
import anystream.plugin.api.ServerEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.file.Path
import java.nio.file.StandardOpenOption.APPEND
import java.nio.file.StandardOpenOption.CREATE
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.io.path.writeLines
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/** Writes who has watched what into the [file], with one line for each title. */
internal class WatchLog(
    private val file: Path,
) : Notifier {
    /** The [CleanUp] can run at the same time. */
    private val lock = Mutex()

    override val events = setOf(ServerEvent.PLAYBACK_WATCHED)

    override suspend fun send(event: ServerEvent) {
        val title = event.title ?: return
        val name = listOfNotNull(title.show, title.name).joinToString(": ")
        val line = listOf(event.time.toString(), event.user?.name.orEmpty(), name).joinToString("\t") { it.replace(Regex("\\s"), " ") }
        write { file.writeLines(listOf(line), options = arrayOf(CREATE, APPEND)) }
    }

    /** Returns how many lines were removed. */
    suspend fun removeBefore(time: Instant): Int =
        write {
            if (!file.exists()) return@write 0
            val lines = file.readLines()
            val kept = lines.filter { line -> Instant.parseOrNull(line.substringBefore('\t'))?.let { it >= time } == true }
            if (kept.size < lines.size) file.writeLines(kept)
            lines.size - kept.size
        }

    /** The server never waits for the threads of a plugin, but blocking all of them stops its other work. */
    private suspend fun <T> write(block: () -> T): T = lock.withLock { withContext(Dispatchers.IO) { block() } }
}

internal class CleanUp(
    private val watchLog: WatchLog,
    private val keptTime: Duration,
    private val log: PluginLog,
) : ScheduledTask {
    override val id = "clean-up"
    override val name = "Clean up the watch log"
    override val description = "Removes old entries from the watch log."
    override val interval = 24.hours

    override suspend fun run() {
        val count = watchLog.removeBefore(Clock.System.now() - keptTime)
        if (count > 0) log.info("Removed $count old lines")
    }
}
