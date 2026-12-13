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

import anystream.commands.LifecycleEvent
import anystream.db.LoudnessCandidate
import anystream.db.LoudnessDao
import anystream.db.SettingsDao
import anystream.di.ServerScope
import anystream.library.workers.LifecyclePublisher
import anystream.service.stream.fileVersion
import anystream.service.stream.music.LoudnessMeter
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.FileSystem
import kotlin.time.Duration.Companion.minutes

/** Has to be increased when files should be analyzed again. */
private const val ANALYZER_VERSION = 1

/** Then the videos have their turn. */
private const val BATCH_SIZE = 25

private val CHECK_INTERVAL = 15.minutes

/** Finds out how loud the tracks of all albums are, one after the other and the newest first. */
@SingleIn(ServerScope::class)
@Inject
class LoudnessScheduler(
    private val meter: LoudnessMeter,
    private val dao: LoudnessDao,
    private val settings: SettingsDao,
    private val work: BackgroundWork,
    private val lifecycle: LifecyclePublisher,
    private val fs: FileSystem,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val wakeUps = Channel<Unit>(Channel.CONFLATED)

    /** The path of the file that is being analyzed. */
    @Volatile
    var currentFile: String? = null
        private set

    suspend fun run() {
        coroutineScope {
            launch {
                lifecycle.events.filterIsInstance<LifecycleEvent.Enriched>().collect { wakeUps.trySend(Unit) }
            }
            while (true) {
                try {
                    processTracks()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.error("Failed to find out how loud tracks are", e)
                }
                withTimeoutOrNull(CHECK_INTERVAL) { wakeUps.receive() }
            }
        }
    }

    private suspend fun processTracks() {
        if (!isEnabled()) return
        val candidates = dao.findCandidates(ANALYZER_VERSION)
        if (candidates.isEmpty() || !meter.isAvailable()) return
        for (files in candidates.chunked(BATCH_SIZE)) {
            val batch = files.filter(::isPending)
            if (batch.isEmpty()) continue
            work.run {
                for (track in batch) {
                    work.awaitIdleProcessor()
                    currentCoroutineContext().ensureActive()
                    if (!isEnabled()) return@run
                    currentFile = track.filePath
                    try {
                        process(track)
                    } finally {
                        currentFile = null
                    }
                }
            }
            // There is something new, which comes first.
            if (!wakeUps.isEmpty) return
        }
    }

    private suspend fun process(track: LoudnessCandidate) {
        try {
            val version = track.readVersion() ?: return
            val loudness = meter.measure(fs.getPath(track.filePath))
            // A file that is still copied or on a disconnected disk gets another chance.
            if (track.readVersion() == version) dao.save(track.id, version, ANALYZER_VERSION, loudness)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Like files that were removed meanwhile, the others are not affected.
            logger.warn("Failed to find out how loud {} is, trying again later", track.filePath, e)
        }
    }

    private suspend fun isEnabled(): Boolean = settings.getBoolean("loudness.enabled", default = true)

    /** Also when the file was replaced. */
    private fun isPending(track: LoudnessCandidate): Boolean {
        val version = track.readVersion() ?: return false
        return track.fileVersion != version || track.analyzerVersion != ANALYZER_VERSION
    }

    private fun LoudnessCandidate.readVersion(): String? =
        try {
            fs.getPath(filePath).fileVersion()
        } catch (_: IOException) {
            null
        }
}
