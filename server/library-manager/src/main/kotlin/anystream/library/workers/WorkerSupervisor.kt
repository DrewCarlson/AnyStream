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
package anystream.library.workers

import anystream.books.BookTagsUpdate
import anystream.db.tables.references.SETTING
import anystream.di.ServerScope
import anystream.library.jobs.ClaimedJob
import anystream.library.jobs.JobDao
import anystream.library.jobs.JobQueue
import anystream.library.jobs.MatchingUpdate
import anystream.library.jobs.ProviderRetries
import anystream.models.Stage
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.future.await
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.jooq.DSLContext
import org.slf4j.LoggerFactory
import kotlin.time.Duration.Companion.seconds

/**
 * Owns the worker pools. [start] launches one [WorkerLoop] per stage per
 * configured pool size; [stop] cancels them.
 *
 * Plan §2.1 / §2.10: pool sizes come from the `setting` table
 * (`workers.<stage>` keys). Defaults match the V2 migration seeds.
 *
 * Does not subscribe to setting changes; restart to pick up new sizes.
 */
@SingleIn(ServerScope::class)
@Inject
class WorkerSupervisor(
    private val queue: JobQueue,
    private val jobDao: JobDao,
    private val workers: Set<Worker>,
    private val db: DSLContext,
    private val scope: CoroutineScope,
    private val bookTags: BookTagsUpdate,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val lock = Mutex()
    private val launched = mutableListOf<Job>()

    /**
     * Launch one [WorkerLoop] per stage per pool size on [scope]. Idempotent;
     * a second call without [stop] in between is a no-op.
     */
    suspend fun start() =
        lock.withLock {
            if (launched.isNotEmpty()) return@withLock
            // Sweep RUNNING rows from a prior process before launching loops.
            // claim() only picks PENDING, so without this any job that was
            // claimed-but-not-completed before shutdown would be stranded
            // (and any FETCH_IMAGE / REFRESH_METADATA work it owned would
            // never complete).
            val recovered = jobDao.recoverStaleClaims(System.currentTimeMillis())
            if (recovered > 0) {
                logger.info("WorkerSupervisor recovered $recovered stale RUNNING jobs")
            }
            jobDao.reconcileRuns(System.currentTimeMillis())
            val poolSizes = readPoolSizes()
            val scanInflightCap = readSettingInt("jobs.scan_inflight_cap", DEFAULT_SCAN_INFLIGHT_CAP)
            Stage.entries.forEach { stage ->
                val pool = poolSizes[stage] ?: 0
                if (pool <= 0) return@forEach
                val template = workers.firstOrNull { it.stage == stage }
                if (template == null) {
                    // No worker registered for this stage yet; skip silently.
                    return@forEach
                }
                repeat(pool) { index ->
                    val worker = AdaptedWorker(template, "${stage.name.lowercase()}-${index + 1}")
                    val loop = WorkerLoop(worker, queue, scanInflightCap = scanInflightCap)
                    // jOOQ's transactionCoroutine blocks the calling thread waiting on a
                    // reactive subscription. Running on Dispatchers.IO keeps that block
                    // off the CPU pool where Default-thread starvation would deadlock.
                    launched += scope.launch(Dispatchers.IO) { loop.run() }
                }
            }
            logger.info("WorkerSupervisor started ${launched.size} loops")
            launched += scope.launch(Dispatchers.IO) { ProviderRetries(db, jobDao).run() }
            launched += scope.launch(Dispatchers.IO) { MatchingUpdate(db, jobDao).run() }
            launched += scope.launch(Dispatchers.IO) { bookTags.run() }
        }

    /** Cancel all launched loops and wait a moment for them to end. Safe to call repeatedly. */
    suspend fun stop() =
        lock.withLock {
            launched.forEach { it.cancel() }
            withTimeoutOrNull(STOP_TIMEOUT) { launched.joinAll() }
            launched.clear()
        }

    private suspend fun readPoolSizes(): Map<Stage, Int> {
        // Defaults match the V2 migration seeds. Changes here must stay in
        // lockstep with the `workers.<stage>` rows so the config UI shows
        // the same numbers a fresh install starts with.
        val defaults = mapOf(
            Stage.DISCOVER to 1,
            Stage.IDENTIFY to 4,
            Stage.ANALYZE to 1,
            Stage.ENRICH to 1,
            Stage.REFRESH_METADATA to 2,
            Stage.FETCH_IMAGE to 4,
        )
        return defaults.mapValues { (stage, default) ->
            readSettingInt("workers.${stage.name.lowercase()}", default)
        }
    }

    private companion object {
        /** Mirrors the `jobs.scan_inflight_cap` row seeded by V2. */
        const val DEFAULT_SCAN_INFLIGHT_CAP = 16
        val STOP_TIMEOUT = 5.seconds
    }

    private suspend fun readSettingInt(
        key: String,
        default: Int,
    ): Int =
        try {
            val raw = db
                .select(SETTING.VALUE)
                .from(SETTING)
                .where(SETTING.KEY.eq(key))
                .fetchAsync()
                .await()
                .firstOrNull()
                ?.value1()
            raw?.trim()?.trim('"')?.toIntOrNull() ?: default
        } catch (_: Throwable) {
            logger.debug("Could not read setting {}, using default {}", key, default)
            default
        }
}

/**
 * Wraps an injected [Worker] to give each loop a stable, distinct
 * [Worker.workerId] for `claimed_by` accounting.
 */
private class AdaptedWorker(
    private val delegate: Worker,
    override val workerId: String,
) : Worker by delegate {
    override val stage: Stage get() = delegate.stage

    override suspend fun run(job: ClaimedJob) = delegate.run(job)
}
