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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.FileSystem
import java.util.concurrent.ConcurrentHashMap

/** Has to be increased when files should be analyzed again. */
private const val ANALYZER_VERSION = 1

/** Finds out how loud the tracks of all albums are, the newest first. */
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
    private val queue = BackgroundQueue(
        name = "find out how loud tracks are",
        idOf = LoudnessCandidate::id,
        findAll = { dao.findCandidates(ANALYZER_VERSION).takeIf { it.isNotEmpty() && meter.isAvailable() }.orEmpty() },
        isEnabled = { settings.getBoolean("loudness.enabled", default = true) },
        isPending = ::isPending,
    )

    private val active: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** The paths of the files that are being analyzed. */
    val currentFiles: List<String> get() = active.sorted()

    suspend fun run() {
        coroutineScope {
            launch {
                lifecycle.events.filterIsInstance<LifecycleEvent.Enriched>().collect { queue.wakeUp() }
            }
            queue.run(work.maxFiles) { work.run { queue.processNext { process(it) } } }
        }
    }

    private suspend fun process(track: LoudnessCandidate) {
        active += track.filePath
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
        } finally {
            active -= track.filePath
        }
    }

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
