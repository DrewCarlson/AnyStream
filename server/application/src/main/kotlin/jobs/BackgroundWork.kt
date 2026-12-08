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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration.Companion.seconds

/** Lets only one job at a time read whole videos, and none starts while players need the processor. */
@SingleIn(ServerScope::class)
@Inject
class BackgroundWork(
    private val transcodeSessionManager: TranscodeSessionManager,
) {
    private val lock = Mutex()

    /** How often to look whether players still need the processor. */
    internal var pollInterval = 30.seconds

    /** Whether somebody watches a video that is converted meanwhile. */
    val isProcessorNeeded: Boolean get() = transcodeSessionManager.isEncodingVideo

    /** The jobs that wait take turns. */
    suspend fun <T> run(block: suspend () -> T): T =
        lock.withLock {
            awaitIdleProcessor()
            block()
        }

    /** For jobs with several steps. */
    suspend fun awaitIdleProcessor() {
        while (isProcessorNeeded) delay(pollInterval)
    }

    /** Somebody waits for a converted download, unlike for anything that is prepared in advance. */
    @Volatile
    var isConvertingDownload = false
}
