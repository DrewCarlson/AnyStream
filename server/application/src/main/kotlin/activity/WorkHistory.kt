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
package anystream.activity

import anystream.di.ServerScope
import anystream.models.api.ActivityHistoryEntry
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityResult
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** New files are often found one after the other. */
private val MAX_WORK_PAUSE = 10.minutes

/** Adds what was prepared in the background to the history, once nothing is left of it. */
@SingleIn(ServerScope::class)
@Inject
class WorkHistory(
    private val source: BackgroundSource,
    private val history: ActivityHistory,
    scope: CoroutineScope,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)
    private val batches = WorkBatches()

    /** Until when the files of each kind are part of an entry. */
    private val savedUntil = mutableMapOf<ActivityKind, Instant>()

    init {
        scope.launch {
            combine(source.tasks, source.totals) { tasks, totals -> tasks.mapNotNull { it.kind }.toSet() to totals }
                .collectLatest { (active, totals) ->
                    update(active, totals)
                    while (batches.isOpen) {
                        delay(BATCH_ENDS_AFTER)
                        update(active, totals)
                    }
                }
        }
    }

    private suspend fun update(
        active: Set<ActivityKind>,
        totals: List<WorkTotals>,
    ) = withContext(NonCancellable) {
        for (entry in batches.update(active, totals, Clock.System.now())) {
            val kind = checkNotNull(entry.kind)
            try {
                val items = source.findFinished(kind, after = savedUntil[kind] ?: Instant.DISTANT_PAST)
                savedUntil[kind] = Clock.System.now()
                history.addAutomatic(kind.name, entry, MAX_WORK_PAUSE, items)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn("Couldn't add {} to the history", entry.kind, e)
            }
        }
    }
}

/** Finds out what was done from the time when a queue has something to do until it is empty, or a day has passed. */
internal class WorkBatches {
    private class Batch(
        val startedAt: Instant,
        /** What was done before. */
        val base: WorkTotals,
    ) {
        var last = base
        var changedAt = startedAt
        var idleSince: Instant? = null
    }

    private val batches = mutableMapOf<ActivityKind, Batch>()

    /** The totals at the end of the last batch of each kind. */
    private val ended = mutableMapOf<ActivityKind, WorkTotals>()

    /** Whether something has to be added later although nothing changes. */
    val isOpen: Boolean get() = batches.isNotEmpty()

    /** Returns what has ended, without what did nothing. */
    fun update(
        active: Set<ActivityKind>,
        totals: List<WorkTotals>,
        now: Instant,
    ): List<ActivityHistoryEntry> =
        totals.mapNotNull { total ->
            val base = ended[total.kind] ?: WorkTotals(total.kind)
            val isActive = total.kind in active
            if (!isActive && total == base && total.kind !in batches) return@mapNotNull null
            val batch = batches.getOrPut(total.kind) { Batch(now, base) }
            if (total != batch.last) {
                batch.last = total
                batch.changedAt = now
            }
            batch.idleSince = if (isActive) null else batch.idleSince ?: now
            val isOver = batch.idleSince?.let { now - it >= BATCH_ENDS_AFTER } == true || now - batch.startedAt >= MAX_BATCH_TIME
            if (!isOver) return@mapNotNull null
            batches -= total.kind
            ended[total.kind] = total
            batch.toEntry().takeIf { it.done > 0 || it.failed > 0 }
        }

    private fun Batch.toEntry(): ActivityHistoryEntry {
        val done = last.done - base.done
        val failed = last.failed - base.failed
        return ActivityHistoryEntry(
            id = 0,
            kind = last.kind,
            result = if (done == 0 && failed > 0) ActivityResult.FAILED else ActivityResult.DONE,
            done = done,
            failed = failed,
            startedAt = startedAt,
            finishedAt = changedAt,
        )
    }
}
