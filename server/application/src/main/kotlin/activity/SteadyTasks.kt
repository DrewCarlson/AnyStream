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

import anystream.models.api.ActivityKind
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import anystream.models.api.ActivityWaitingReason
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Work that ends sooner is never shown. */
internal val APPEARS_AFTER = 2.seconds
internal val STAYS_FOR = 5.seconds
internal val DONE_FOR = 5.seconds

/** Work that goes on within this time never stopped. */
internal val SHORT_GAP = 2.seconds

/** Shorter waits are part of the work. */
internal val HIDDEN_WAIT = 10.seconds

private const val MAX_CURRENT = 4

/**
 * Decides which tasks are shown, so that nothing flickers however short and often the work is. The times are from any
 * steady source, and only have to increase.
 */
internal class SteadyTasks {
    private val rows = LinkedHashMap<String, Row>()

    /** When the result of [update] changes by itself, null when it doesn't. */
    var changesAt: Duration? = null
        private set

    /** The tasks to show at [time], in their order. */
    fun update(
        tasks: List<ActivityTask>,
        time: Duration,
        now: Instant,
    ): List<ActivityTask> {
        changesAt = null
        val byId = tasks.associateBy { it.id }
        for (task in byId.values) rows.getOrPut(task.id) { Row(task, time) }.update(task, time, now)
        rows.filterKeys { it !in byId }.values.forEach { it.miss(time) }
        val shown = rows.mapValues { (_, row) -> row.view(time) }
        rows.values.removeAll { it.isOver }
        // The order of the kinds is fixed, and within a kind the one that started first stays the first.
        return shown.values.filterNotNull().sortedBy { it.kind?.ordinal ?: Int.MAX_VALUE }
    }

    /** It then disappears as soon as its work has stopped, as it isn't done. */
    fun cancel(id: String) {
        rows[id]?.cancel()
    }

    /** It then disappears without being done, unless more of its work follows soon. */
    fun stop(id: String) {
        rows[id]?.stop()
    }

    private fun checkAgainAt(time: Duration) {
        changesAt = minOf(changesAt ?: time, time)
    }

    private inner class Row(
        private var task: ActivityTask,
        private val since: Duration,
    ) {
        private var isCancelled = false

        /** Whether the source knows that it was cancelled. What can be cancelled after that is new. */
        private var isStopping = false
        private var isStopped = false
        var isOver = false
            private set
        private var shownAt: Duration? = null
        private var goneAt: Duration? = null
        private var waitsSince: Duration? = null

        /** Also when it is known from the start that it takes long. */
        private var isLongWait = false
        private var furthest = 0f
        private var timeLeft = TimeLeft()
        private var last: ActivityTask? = null

        fun cancel() {
            isCancelled = true
            isStopping = false
        }

        fun stop() {
            isStopped = true
        }

        fun update(
            newTask: ActivityTask,
            time: Duration,
            now: Instant,
        ) {
            val endedAt = goneAt
            goneAt = null
            isStopped = false
            // More of the same work later, a new list of it, or only its pictures.
            if (endedAt != null || newTask.done < task.done || (newTask.total == null) != (task.total == null)) {
                furthest = 0f
                timeLeft = TimeLeft()
            }
            if (isCancelled) {
                if (!newTask.canCancel) isStopping = true
                val isNew = (isStopping && newTask.canCancel) || (endedAt != null && time - endedAt >= SHORT_GAP)
                if (isNew) isCancelled = false
            }
            task = newTask.copy(
                current = newTask.current.take(MAX_CURRENT),
                currentItems = newTask.currentItems.take(MAX_CURRENT),
            )
            if (task.state != ActivityState.WAITING) {
                waitsSince = null
                isLongWait = false
            } else {
                val start = waitsSince ?: time.also { waitsSince = it }
                val isPlanned = task.waitingUntil?.let { it - now >= HIDDEN_WAIT } == true
                if (time - start >= HIDDEN_WAIT || isPlanned || task.waiting == ActivityWaitingReason.PAUSED) isLongWait = true
                if (!isLongWait) checkAgainAt(start + HIDDEN_WAIT)
            }
        }

        fun miss(time: Duration) {
            if (goneAt == null) goneAt = time
        }

        fun view(time: Duration): ActivityTask? {
            val gone = goneAt
            val shown = shownAt
            return when {
                gone != null && shown == null -> {
                    if (time - gone >= SHORT_GAP) isOver = true else checkAgainAt(gone + SHORT_GAP)
                    null
                }

                gone != null -> {
                    viewEnd(gone, shown!!, time)
                }

                shown == null && !canAppear(time) -> {
                    null
                }

                else -> {
                    if (shown == null) shownAt = time
                    viewWork(time).also { last = it }
                }
            }
        }

        private fun canAppear(time: Duration): Boolean {
            // Without anything else it is no work at all yet.
            if (task.state == ActivityState.WAITING && !isLongWait) return false
            if (time - since >= APPEARS_AFTER) return true
            checkAgainAt(since + APPEARS_AFTER)
            return false
        }

        private fun viewWork(time: Duration): ActivityTask {
            if (isLongWait) {
                timeLeft.pause()
                return task.copy(secondsLeft = null).withProgress()
            }
            val running = task.copy(
                state = ActivityState.RUNNING,
                waiting = null,
                waitingUntil = null,
                canRetry = false,
                canCancel = task.canCancel && !isCancelled,
            )
            val secondsLeft = if (task.kind == ActivityKind.METADATA) null else timeLeft.update(task, time)
            return running.copy(secondsLeft = secondsLeft).withProgress()
        }

        private fun ActivityTask.withProgress(): ActivityTask {
            furthest = maxOf(furthest, progress ?: return this)
            val counted = copy(shownProgress = null).progress
            return copy(shownProgress = furthest.takeIf { counted == null || it > counted })
        }

        private fun viewEnd(
            gone: Duration,
            shown: Duration,
            time: Duration,
        ): ActivityTask? {
            val previous = checkNotNull(last)
            val doneAt = gone + SHORT_GAP
            val isDone = !isCancelled && !isStopped && previous.state != ActivityState.WAITING
            val end = when {
                isCancelled -> gone
                isDone -> doneAt + DONE_FOR
                else -> maxOf(doneAt, shown + STAYS_FOR)
            }
            if (time >= end) {
                isOver = true
                return null
            }
            if (isDone && time < doneAt) checkAgainAt(doneAt) else checkAgainAt(end)
            return if (isDone && time >= doneAt) previous.toDone() else previous
        }
    }
}

private fun ActivityTask.toDone() =
    copy(
        state = ActivityState.DONE,
        done = total ?: done,
        current = emptyList(),
        currentItems = emptyList(),
        secondsLeft = null,
        canCancel = false,
        shownProgress = null,
    )

/** Tells how long the rest takes, but only when there was enough work to know that. Waiting doesn't count. */
private class TimeLeft {
    private class Sample(
        val worked: Duration,
        val done: Int,
        val total: Int,
    )

    private val samples = ArrayDeque<Sample>()
    private var worked = ZERO
    private var secondsLeft: Long? = null

    /** The time since then isn't part of [worked] yet. Null while it waits. */
    private var worksSince: Duration? = null

    fun pause() {
        worksSince = null
    }

    fun update(
        task: ActivityTask,
        time: Duration,
    ): Long? {
        worksSince?.let { worked += time - it }
        worksSince = time.takeIf { task.state == ActivityState.RUNNING }
        val total = task.total ?: return null
        val last = samples.lastOrNull()
        if (last == null || worked - last.worked >= SAMPLE_INTERVAL) {
            samples += Sample(worked, task.done, total)
            while (worked - samples.first().worked > MAX_WINDOW) samples.removeFirst()
            secondsLeft = estimate()
        }
        return secondsLeft?.takeIf { task.done < total }
    }

    private fun estimate(): Long? {
        val now = samples.last()
        val first = samples.first()
        val before = samples.lastOrNull { now.worked - it.worked >= MIN_TIME } ?: return null
        val done = now.done - first.done
        if (done < MIN_ITEMS || now.total - before.total >= before.total * MAX_GROWTH) return null
        val seconds = (now.worked - first.worked).inWholeSeconds * (now.total - now.done) / done
        // It is an estimate, and shouldn't change all the time.
        return (seconds + 30) / 60 * 60
    }

    private companion object {
        const val MIN_ITEMS = 10
        const val MAX_GROWTH = 0.1
        val MIN_TIME = 300.seconds
        val SAMPLE_INTERVAL = 30.seconds

        /** Files of other sizes can have been processed before. */
        val MAX_WINDOW = 1800.seconds
    }
}
