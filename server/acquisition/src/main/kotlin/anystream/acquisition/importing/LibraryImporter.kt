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
package anystream.acquisition.importing

import anystream.acquisition.AcquisitionStates
import anystream.db.AcquisitionDao
import anystream.di.ServerScope
import anystream.library.files.LibraryFiles
import anystream.models.AcquisitionId
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionState
import anystream.models.ContentAccess
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** After that many unexpected errors, or changes in between, a person has to look at it. */
private const val MAX_ERRORS = 3
private const val MAX_REPETITIONS = 20

/** How often missing files are looked for again. */
private const val MAX_SEARCHES = 6

/** By then, the state of a cancelled download was changed, or that has failed. */
private val CANCEL_TIME = 1.minutes

/** Runs the import of each download in the background until it's done, and tries again what only has to wait. */
@SingleIn(ServerScope::class)
@ContributesBinding(
    scope = ServerScope::class,
    binding = binding<Importer>(),
)
@Inject
class LibraryImporter(
    private val downloads: DownloadImport,
    private val dao: AcquisitionDao,
    private val states: AcquisitionStates,
    private val library: LibraryFiles,
    private val history: AcquisitionHistory,
    private val scope: CoroutineScope,
) : Importer {
    /** One import in the background. */
    private class Work(
        @Volatile
        var replacesFile: Boolean,
    ) {
        /** What a person was asked about before, and wants to be replaced. */
        var replacedFiles = emptySet<Int>()
        val stopping = CompletableDeferred<Unit>()

        /** Asked for again while it was about to end. */
        @Volatile
        var isRepeated = false
        lateinit var job: Job
    }

    private val logger = LoggerFactory.getLogger(this::class.java)
    private val lock = Any()
    private val works = mutableMapOf<AcquisitionId, Work>()
    private val cancelled = mutableMapOf<AcquisitionId, TimeMark>()

    internal var waitingTime: Duration = 1.minutes
    internal var analyzingTime: Duration = 5.seconds
    internal var searchTime: Duration = 5.seconds
    internal var timeSource: TimeSource = TimeSource.Monotonic

    override suspend fun start() {
        attempt("finish moving files") { library.finishInterrupted() }
        val stopped = dao.findEntries(ContentAccess.All, setOf(AcquisitionState.IMPORTING, AcquisitionState.NEEDS_ATTENTION))
        stopped.forEach { entry ->
            val id = entry.acquisition.id
            attempt("finish the interrupted import $id") { downloads.finishStarted(id) }
        }
        attempt("clean up after imports") { downloads.cleanUpEnded() }
        attempt("put back files") { history.finishInterruptedRestores() }
        stopped.filter { it.acquisition.state == AcquisitionState.IMPORTING }.forEach { request(it.acquisition.id) }
    }

    /** The rest and the scan shouldn't wait for it. */
    private suspend fun attempt(
        name: String,
        action: suspend () -> Unit,
    ) {
        try {
            action()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error("Failed to {}", name, e)
        }
    }

    override fun resume(id: AcquisitionId) {
        synchronized(lock) {
            cancelled.values.removeAll { it.elapsedNow() >= CANCEL_TIME }
            if (id !in cancelled && works[id]?.job?.isActive != true) request(id, replacesFile = false)
        }
    }

    override fun request(
        id: AcquisitionId,
        replacesFile: Boolean,
    ) {
        synchronized(lock) {
            cancelled -= id
            val present = works[id]
            if (present != null && !present.stopping.isCompleted && present.job.isActive) {
                if (replacesFile) present.replacesFile = true
                present.isRepeated = true
                return
            }
            val work = Work(replacesFile)
            works[id] = work
            work.job = scope.launch {
                // A canceled import still completes its last file.
                present?.job?.join()
                try {
                    runImport(id, work)
                } finally {
                    synchronized(lock) { if (works[id] === work) works.remove(id) }
                }
            }
        }
    }

    override suspend fun cancel(id: AcquisitionId) {
        val work = synchronized(lock) {
            cancelled[id] = timeSource.markNow()
            works[id]?.also { it.stopping.complete(Unit) }
        }
        work?.job?.join()
        downloads.finishStarted(id, isAbandoned = true)
    }

    private suspend fun runImport(
        id: AcquisitionId,
        work: Work,
    ) {
        var errors = 0
        var repetitions = 0
        var searches = 0
        while (!work.stopping.isCompleted) {
            work.isRepeated = false
            val progress = try {
                if (work.replacesFile) {
                    work.replacedFiles = downloads.findConflicts(id)
                    work.replacesFile = false
                }
                downloads
                    .run(id, work.replacedFiles, waitsForFiles = searches < MAX_SEARCHES) { work.stopping.isCompleted }
                    .also { errors = 0 }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.error("Failed to import the download {}", id, e)
                errors++
                if (errors >= MAX_ERRORS) giveUp(id)
                ImportProgress.WAITING
            }
            if (progress == ImportProgress.FILES_MISSING) searches++ else searches = 0
            when (progress) {
                ImportProgress.FINISHED -> {
                    if (end(id, work)) return
                }

                ImportProgress.REPEAT -> {
                    repetitions++
                    val hasFailed = repetitions >= MAX_REPETITIONS && !giveUp(id)
                    if (hasFailed) withTimeoutOrNull(waitingTime) { work.stopping.await() }
                }

                ImportProgress.WAITING -> {
                    repetitions = 0
                    withTimeoutOrNull(waitingTime) { work.stopping.await() }
                }

                ImportProgress.FILES_MISSING -> {
                    withTimeoutOrNull(searchTime) { work.stopping.await() }
                }

                ImportProgress.ANALYZING -> {
                    withTimeoutOrNull(analyzingTime) { work.stopping.await() }
                }
            }
        }
    }

    /** Returns false when it was asked for again in the meantime. */
    private fun end(
        id: AcquisitionId,
        work: Work,
    ): Boolean =
        synchronized(lock) {
            if (work.isRepeated && !work.stopping.isCompleted) return@synchronized false
            if (works[id] === work) works.remove(id)
            true
        }

    /** @return false when even that couldn't be stored, so that it's tried again later. */
    private suspend fun giveUp(id: AcquisitionId): Boolean =
        try {
            states.move(id, AcquisitionState.IMPORTING, AcquisitionState.NEEDS_ATTENTION, AcquisitionReason.CLIENT_ERROR)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error("Failed to stop the import {}", id, e)
            false
        }
}
