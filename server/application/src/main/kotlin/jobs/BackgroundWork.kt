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
package anystream.jobs

import anystream.di.ServerScope
import anystream.service.stream.TranscodeSessionManager
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.time.Duration.Companion.seconds

/** Each file needs up to two threads, and most of the processor stays free for everything else. */
private const val THREADS_PER_FILE = 4

/** More would only wait for the disk. */
private const val MAX_FILES = 4

/** Lets only a few files at a time be read as a whole, and none is started while players need the processor. */
@SingleIn(ServerScope::class)
class BackgroundWork(
    private val transcodeSessionManager: TranscodeSessionManager,
    /** How many files are read at the same time, by all jobs together. */
    val maxFiles: Int,
) {
    @Inject
    constructor(transcodeSessionManager: TranscodeSessionManager) : this(
        transcodeSessionManager,
        maxFiles = (Runtime.getRuntime().availableProcessors() / THREADS_PER_FILE).coerceIn(1, MAX_FILES),
    )

    private val permits = Semaphore(maxFiles)

    /** How often to look whether players still need the processor. */
    internal var pollInterval = 5.seconds

    /** Whether somebody watches a video that is converted meanwhile. */
    val isProcessorNeeded: Boolean get() = transcodeSessionManager.isEncodingVideo

    /** Reads a single file in [block], so that the jobs that wait take turns after each file. */
    suspend fun <T> run(block: suspend () -> T): T =
        permits.withPermit {
            awaitIdleProcessor()
            block()
        }

    /** For what only needs the processor. */
    suspend fun awaitIdleProcessor() {
        while (isProcessorNeeded) delay(pollInterval)
    }

    /** Somebody waits for a converted download, unlike for anything that is prepared in advance. */
    @Volatile
    var isConvertingDownload = false
}
