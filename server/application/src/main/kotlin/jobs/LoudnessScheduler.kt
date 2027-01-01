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
import anystream.db.BackgroundFailureDao
import anystream.db.LoudnessCandidate
import anystream.db.LoudnessDao
import anystream.db.SettingsDao
import anystream.di.ServerScope
import anystream.library.workers.LifecyclePublisher
import anystream.models.MediaLinkId
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityWaitingReason
import anystream.service.stream.fileVersion
import anystream.service.stream.music.LoudnessException
import anystream.service.stream.music.LoudnessMeter
import anystream.settings.ServerSettings
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.FileSystem

/** Has to be increased when files should be analyzed again. */
private const val ANALYZER_VERSION = 1

/** Finds out how loud the tracks of all albums are, the newest first. */
@SingleIn(ServerScope::class)
@Inject
class LoudnessScheduler(
    private val meter: LoudnessMeter,
    private val dao: LoudnessDao,
    private val failures: BackgroundFailureDao,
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
        isEnabled = { settings.get(ServerSettings.MeasureLoudness) },
        isPending = ::isPending,
        findObstacle = { ActivityWaitingReason.PAUSED.takeIf { work.isPaused() } },
    )

    val state: StateFlow<BackgroundState> get() = queue.state

    /** The names of the files that are being analyzed. */
    val currentFiles: List<String> get() = state.value.current

    suspend fun run() {
        coroutineScope {
            launch {
                lifecycle.events.filterIsInstance<LifecycleEvent.Enriched>().collect { queue.wakeUp() }
            }
            launch { work.pauseState.drop(1).collect { queue.onObstacleChanged() } }
            queue.run(work.maxFiles) {
                work.run {
                    queue.processNext { track -> queue.reading(fileNameOf(track.filePath), track.id) { process(track) } }
                }
            }
        }
    }

    /** Look again whether something can be done. */
    fun wakeUp() = queue.wakeUp()

    /** Analyzes the files [ids] once more. */
    suspend fun retry(ids: Collection<MediaLinkId>) {
        dao.forget(ids)
        queue.wakeUp()
    }

    private suspend fun process(track: LoudnessCandidate) {
        val version = track.readVersion() ?: return
        try {
            var problem: LoudnessException? = null
            val loudness = try {
                meter.measure(fs.getPath(track.filePath))
            } catch (e: LoudnessException) {
                problem = e
                e.known
            }
            // A file that is still copied or on a disconnected disk gets another chance.
            if (track.readVersion() != version) return
            dao.save(track.id, version, ANALYZER_VERSION, loudness)
            if (problem == null) {
                failures.delete(ActivityKind.LOUDNESS, listOf(track.id))
                queue.count(track.id, isSuccessful = true, track.id)
            } else {
                logger.warn("Can't find out how loud {} is: {}", track.filePath, problem.message)
                saveFailure(track, version, problem)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Like files that were removed meanwhile, the others are not affected.
            logger.warn("Failed to find out how loud {} is, trying again later", track.filePath, e)
            if (track.readVersion() == version) saveFailure(track, version, e)
        }
    }

    private suspend fun saveFailure(
        track: LoudnessCandidate,
        version: String,
        problem: Exception,
    ) {
        val isNew = failures.save(ActivityKind.LOUDNESS, track.id, version, problem.message)
        if (isNew) queue.count(track.id, isSuccessful = false, track.id)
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
