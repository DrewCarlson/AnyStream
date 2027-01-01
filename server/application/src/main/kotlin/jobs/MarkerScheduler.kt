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
import anystream.db.MarkerCandidate
import anystream.db.MarkerDao
import anystream.db.SettingsDao
import anystream.di.ServerScope
import anystream.library.workers.LifecyclePublisher
import anystream.models.MediaLinkId
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityWaitingReason
import anystream.service.stream.fileVersion
import anystream.service.stream.markers.EpisodeSound
import anystream.service.stream.markers.MarkerDetector
import anystream.service.stream.markers.MarkerException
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
import java.nio.file.Path
import kotlin.math.abs

/** Has to be increased when files should be analyzed again. */
private const val DETECTOR_VERSION = 1

/** A season needs this many, as less can't tell a common part from a coincidence. */
private const val MIN_EPISODES = 3

/** Each episode is compared with the nearest ones, as intros change in long seasons. */
private const val MAX_NEIGHBORS = 5

/** Finds the intros and credits of episodes and films, the newest titles first. */
@SingleIn(ServerScope::class)
@Inject
class MarkerScheduler(
    private val detector: MarkerDetector,
    private val dao: MarkerDao,
    private val failures: BackgroundFailureDao,
    private val settings: SettingsDao,
    private val work: BackgroundWork,
    private val lifecycle: LifecyclePublisher,
    private val fs: FileSystem,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val queue = BackgroundQueue(
        name = "find intros and credits",
        idOf = { files: List<MarkerCandidate> -> files.first().titleId },
        findAll = ::findTitles,
        isEnabled = ::isEnabled,
        isPending = ::isPending,
        amountOf = { files -> files.count(::isPossiblyPending).coerceAtLeast(1) },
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
            queue.run(work.maxFiles) { queue.processNext { processTitle(it) } }
        }
    }

    /** Look again whether something can be done. */
    fun wakeUp() = queue.wakeUp()

    /** Analyzes the files [ids] once more. */
    suspend fun retry(ids: Collection<MediaLinkId>) {
        dao.forget(ids)
        queue.wakeUp()
    }

    /** The files of each title that may not be finished. */
    private suspend fun findTitles(): List<List<MarkerCandidate>> {
        if (!detector.isAvailable()) return emptyList()
        // Keeps the order.
        return dao
            .findCandidates()
            .groupBy { it.titleId }
            .values
            .filter { files -> files.any(::isPossiblyPending) && (files.first().isFilm || files.hasEnoughEpisodes()) }
    }

    private suspend fun processTitle(files: List<MarkerCandidate>) {
        try {
            if (files.first().isFilm) processFilm(files) else processSeason(files)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Like files that were removed meanwhile, the others are not affected.
            logger.warn("Failed to find intros and credits of {}", files.first().filePath, e)
        }
    }

    private suspend fun processFilm(files: List<MarkerCandidate>) {
        val pending = files.filter { it.readVersion() != null && (needsScan(it) || it.comparedAs != it.titleId) }
        pending.processEach { film ->
            val version = film.readVersion()
            val result = film.analyze { detector.findFilmCredits(it) }
            // A file that is still copied or on a disconnected disk gets another chance.
            if (version != null && film.readVersion() == version) {
                dao.saveScan(film.id, version, DETECTOR_VERSION, fingerprint = null)
                dao.saveMarkers(film.id, film.titleId, listOfNotNull(result.getOrNull()))
                saveResult(film, version, result.exceptionOrNull())
            }
        }
    }

    private suspend fun processSeason(files: List<MarkerCandidate>) {
        val scanned = mutableMapOf<MediaLinkId, MarkerCandidate>()
        val isComplete = files.filter { needsScan(it) }.processEach { file -> scanEpisode(file)?.let { scanned[file.id] = it } }
        if (!isComplete) return
        val episodes = files.map { scanned[it.id] ?: it }
        val pending = episodes.filter { it.fileVersion != null && it.comparedAs != it.titleId }
        if (pending.isEmpty() || !compareEpisodes(episodes, pending)) return
        // The others are counted already.
        pending.filter { it.id !in scanned }.forEach { queue.count(it.titleId, isSuccessful = true, it.id) }
    }

    /** @return false when the user has turned it off meanwhile, the rest follows once it is on again. */
    private suspend fun List<MarkerCandidate>.processEach(process: suspend (MarkerCandidate) -> Unit): Boolean =
        all { file ->
            work.runUnlessPaused {
                if (!isEnabled()) return@runUnlessPaused false
                queue.reading(fileNameOf(file.filePath), file.id) {
                    try {
                        process(file)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        file.readVersion()?.let { saveResult(file, it, e) }
                        throw e
                    }
                }
                true
            }
        }

    private suspend fun isEnabled(): Boolean = settings.get(ServerSettings.DetectMarkers)

    /** Returns null when the file can't be read at the moment. */
    private suspend fun scanEpisode(episode: MarkerCandidate): MarkerCandidate? {
        val version = episode.readVersion() ?: return null
        val result = try {
            episode.analyze { detector.listen(it) }
        } catch (e: IOException) {
            logger.warn("Failed to listen to {}, trying again later", episode.filePath, e)
            if (episode.readVersion() == version) saveResult(episode, version, e)
            return null
        }
        if (episode.readVersion() != version) return null
        val sound = result.getOrNull()
        dao.saveScan(episode.id, version, DETECTOR_VERSION, sound?.toByteArray())
        saveResult(episode, version, result.exceptionOrNull())
        return episode.copy(
            fileVersion = version,
            detectorVersion = DETECTOR_VERSION,
            comparedAs = null,
            hasFingerprint = sound != null,
        )
    }

    private suspend fun saveResult(
        file: MarkerCandidate,
        version: String,
        problem: Throwable?,
    ) {
        if (problem == null) {
            failures.delete(ActivityKind.MARKERS, listOf(file.id))
            queue.count(file.titleId, isSuccessful = true, file.id)
        } else if (failures.save(ActivityKind.MARKERS, file.id, version, problem.message)) {
            queue.count(file.titleId, isSuccessful = false, file.id)
        }
    }

    /**
     * Compare the [pending] episodes, and those that have them as a neighbor.
     *
     * @return false when the user has turned it off meanwhile.
     */
    private suspend fun compareEpisodes(
        episodes: List<MarkerCandidate>,
        pending: List<MarkerCandidate>,
    ): Boolean {
        val current = episodes.filter { it.detectorVersion == DETECTOR_VERSION }
        val usable = current.filter { it.hasFingerprint }
        val pendingIds = pending.map { it.id }.toSet()
        val sounds = mutableMapOf<MediaLinkId, EpisodeSound>()
        val order = current
            .filter { episode -> episode.id in pendingIds || usable.findNeighbors(episode).any { it.id in pendingIds } }
            // An interrupted comparison starts again as long as one is pending, so these come last.
            .sortedWith(compareBy({ it.id in pendingIds }, { it.episodeNumber }))
        for (episode in order) {
            work.awaitResume()
            // Doesn't read any media files.
            work.awaitIdleProcessor()
            if (!isEnabled()) return false
            val neighbors = usable.findNeighbors(episode)
            val group = (neighbors + episode).filter { it.hasFingerprint }
            // Long seasons don't fit into the memory.
            sounds.keys.retainAll(group.map { it.id }.toSet())
            group.forEach { file ->
                if (file.id !in sounds) dao.findFingerprint(file.id)?.let { sounds[file.id] = EpisodeSound.fromByteArray(it) }
            }
            val markers = sounds[episode.id]
                ?.let { sound -> detector.compare(sound, neighbors.mapNotNull { sounds[it.id] }) }
                .orEmpty()
            logger.debug("Found in {}: {}", episode.filePath, markers)
            dao.saveMarkers(episode.id, episode.titleId, markers)
        }
        return true
    }

    /** Those with fewer episodes first, so that as many as possible are different. */
    private fun List<MarkerCandidate>.hasEnoughEpisodes(): Boolean =
        sortedBy { it.episodeIds.size }.takeDifferent(MIN_EPISODES).size == MIN_EPISODES

    private fun List<MarkerCandidate>.findNeighbors(episode: MarkerCandidate): List<MarkerCandidate> =
        filterNot { it.sharesEpisode(episode) }
            .sortedWith(compareBy({ abs(it.episodeNumber - episode.episodeNumber) }, { it.episodeNumber }))
            .takeDifferent(MAX_NEIGHBORS)

    /** Files with the same episode sound the same everywhere, so only one of them counts. */
    private fun List<MarkerCandidate>.takeDifferent(count: Int): List<MarkerCandidate> {
        val different = mutableListOf<MarkerCandidate>()
        for (file in this) {
            if (different.size == count) break
            if (different.none { it.sharesEpisode(file) }) different += file
        }
        return different
    }

    private fun MarkerCandidate.sharesEpisode(other: MarkerCandidate): Boolean = episodeIds.any { it in other.episodeIds }

    private suspend fun <T> MarkerCandidate.analyze(block: suspend (Path) -> T): Result<T> =
        try {
            Result.success(block(fs.getPath(filePath)))
        } catch (e: MarkerException) {
            logger.warn("Can't find intros and credits in {}: {}", filePath, e.message)
            Result.failure(e)
        }

    /** Without reading the disk, which would take long for a whole library. */
    private fun isPossiblyPending(file: MarkerCandidate): Boolean =
        file.scannedVersion == null || file.scannedVersion != file.fileVersion ||
            file.detectorVersion != DETECTOR_VERSION || file.comparedAs != file.titleId

    /** Whether there is something to do for a title, see [processFilm] and [processSeason]. */
    private fun isPending(files: List<MarkerCandidate>): Boolean =
        files.any { file ->
            val isCompared = file.comparedAs == file.titleId
            needsScan(file) || when {
                isCompared -> false
                file.isFilm -> file.readVersion() != null
                else -> file.fileVersion != null && file.detectorVersion == DETECTOR_VERSION
            }
        }

    /** Also when the file was replaced. */
    private fun needsScan(file: MarkerCandidate): Boolean {
        val version = file.readVersion() ?: return false
        return file.fileVersion != version || file.detectorVersion != DETECTOR_VERSION
    }

    private fun MarkerCandidate.readVersion(): String? =
        try {
            fs.getPath(filePath).fileVersion()
        } catch (_: IOException) {
            null
        }
}
