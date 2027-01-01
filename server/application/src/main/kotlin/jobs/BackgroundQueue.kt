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

import anystream.models.MediaLinkId
import anystream.models.api.ActivityWaitingReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeSource

private val CHECK_INTERVAL = 15.minutes

/** Then the reason is probably not the item, like a full disk. */
private const val MAX_FAILURES = 3

/** How many items are checked before others hear about it. */
private const val CHECKS_PER_UPDATE = 1000

/**
 * Gives several workers something to do without letting them wait for each other. What is new comes before the rest.
 *
 * @param name What the workers do, for the log.
 * @param idOf Items with the same id are never processed at the same time.
 * @param findAll What may have to be done, in this order.
 * @param isPending For what takes too long to find out before the first item is processed. Checked for all of them
 * meanwhile, to know how many there are, and right before an item is processed.
 * @param amountOf How many files belong to an item.
 * @param findObstacle Why only urgent items may be processed at the moment.
 */
internal class BackgroundQueue<T : Any>(
    private val name: String,
    private val idOf: (T) -> Any,
    private val findAll: suspend () -> List<T>,
    private val isEnabled: suspend () -> Boolean,
    private val isPending: (T) -> Boolean = { true },
    private val amountOf: (T) -> Int = { 1 },
    private val findObstacle: suspend () -> ActivityWaitingReason? = { null },
) {
    private enum class Check { UNKNOWN, PENDING, GONE }

    /** Its [check] is only used with the [stateLock]. */
    private class Entry<T>(
        val item: T,
        val amount: Int,
        var check: Check,
    )

    private class Active(
        val amount: Int,
        var counted: Int = 0,
    )

    private val logger = LoggerFactory.getLogger(this::class.java)

    /** Increased when there may be something new to do. */
    private val changes = MutableStateFlow(0L)

    /** What is processed at the moment, by its id. */
    private val active = ConcurrentHashMap<Any, Active>()

    /** Those that were passed over because they are [active], and may have changed meanwhile. */
    private val skipped: MutableSet<Any> = ConcurrentHashMap.newKeySet()

    /** Only one worker at a time chooses its next item. */
    private val choosing = Mutex()

    /** What was found after change [listedChange], by its id. */
    private var entries: Map<Any, Entry<T>> = emptyMap()

    /** Those of [entries] that no worker looked at yet. */
    private var remaining = emptyList<Entry<T>>().iterator()
    private var listedChange: Long? = null
    private var listedAt = TimeSource.Monotonic.markNow()
    private val listings = MutableStateFlow<List<Entry<T>>>(emptyList())

    /** How many items in a row failed. */
    private val failures = AtomicInteger()

    /** The items whose last attempt failed, by their id and the latest at the end. Only used with the [stateLock]. */
    private val failedIds = LinkedHashSet<Any>()

    private val meter = WorkMeter()
    private val stateLock = Any()
    private var current = emptyList<Pair<String, MediaLinkId?>>()
    private var obstacle: ActivityWaitingReason? = null

    /** When the remaining items are tried again after too many failures. */
    private var retryAt: Instant? = null

    /** Whether all items were checked at least once, later ones are only a few. */
    private var isMeasured = false

    val state: StateFlow<BackgroundState> get() = meter.state

    /** Large libraries aren't listed again for each new file while there is something left to do. */
    var minListInterval = 10.seconds

    fun wakeUp() = changes.update { it + 1 }

    /** Has to be called when the obstacle can have changed. */
    suspend fun onObstacleChanged() {
        val newObstacle = findObstacle()
        change { obstacle = newObstacle }
        wakeUp()
    }

    fun isActive(id: Any): Boolean = active.containsKey(id)

    /** While no worker can start with something. */
    suspend fun <R> whileChoosing(block: suspend () -> R): R = choosing.withLock { block() }

    /** Lets [workers] call [processNext] until it returns false, and again when there is something new. */
    suspend fun run(
        workers: Int,
        processNext: suspend () -> Boolean,
    ) = coroutineScope {
        launch { listings.collectLatest(::measure) }
        launch {
            // Also while all workers wait or are busy, so that others know what is left.
            changes.collect {
                refresh()
                delay(minListInterval)
            }
        }
        repeat(workers) {
            launch {
                while (true) {
                    val seen = changes.value
                    val canContinue = try {
                        processNext().also { failures.set(0) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logger.error("Failed to {}", name, e)
                        !hasTooManyFailures()
                    }
                    if (!canContinue) withTimeoutOrNull(CHECK_INTERVAL) { changes.first { it != seen } } ?: wakeUp()
                }
            }
        }
    }

    /** The remaining items would probably fail as well then. They are tried later, before those that failed. */
    private suspend fun hasTooManyFailures(): Boolean {
        if (failures.incrementAndGet() < MAX_FAILURES) return false
        failures.set(0)
        choosing.withLock {
            remaining = emptyList<Entry<T>>().iterator()
            change {
                failedIds
                    .filterNot(::isActive)
                    .mapNotNull { entries[it] }
                    .filter { it.check == Check.GONE }
                    .forEach { it.check = Check.PENDING }
                retryAt = Clock.System.now() + CHECK_INTERVAL
            }
        }
        return true
    }

    /**
     * Returns false when there is nothing left to do.
     *
     * @param findUrgent What comes before everything else, also when the queue isn't enabled or has an obstacle.
     */
    suspend fun processNext(
        findUrgent: suspend () -> T? = { null },
        process: suspend (T) -> Unit,
    ): Boolean {
        val item = choosing.withLock { (findUrgent() ?: findNext())?.also(::activate) } ?: return false
        val id = idOf(item)
        try {
            process(item)
            synchronized(stateLock) { failedIds.remove(id) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            addFailed(id)
            throw e
        } finally {
            change { active -= id }
            if (skipped.remove(id)) wakeUp()
        }
        return true
    }

    /** Shows the name of a [file] while it is processed. */
    suspend fun <R> reading(
        file: String,
        id: MediaLinkId? = null,
        block: suspend () -> R,
    ): R {
        val shown = file to id
        change { current = current + shown }
        try {
            return block()
        } finally {
            change { current = current - shown }
        }
    }

    /** Counts a [file] of the item [id], which is processed at the moment. */
    fun count(
        id: Any,
        isSuccessful: Boolean,
        file: MediaLinkId? = null,
    ) = change(isSuccessful, file) { active[id]?.run { counted = minOf(counted + 1, amount) } }

    private fun addFailed(id: Any) =
        synchronized(stateLock) {
            failedIds.remove(id)
            failedIds.add(id)
        }

    private fun activate(item: T) {
        val id = idOf(item)
        change {
            entries[id]?.check = Check.GONE
            active[id] = Active(amountOf(item))
        }
    }

    private suspend fun findNext(): T? {
        while (true) {
            if (!prepare()) return null
            for (entry in remaining) {
                if (synchronized(stateLock) { entry.check == Check.GONE }) continue
                // Whoever takes it marks it as gone. Until then it counts as left, so that the work doesn't seem to be done.
                val isPending = try {
                    isPending(entry.item)
                } catch (e: Exception) {
                    synchronized(stateLock) { entry.check = Check.GONE }
                    addFailed(idOf(entry.item))
                    throw e
                }
                if (isPending) return entry.item
                synchronized(stateLock) { markDone(entry) }
            }
            if (listedChange == changes.value) {
                change()
                return null
            }
        }
    }

    /** There is nothing to do for it anymore. Only used with the [stateLock]. */
    private fun markDone(entry: Entry<T>) {
        entry.check = Check.GONE
        failedIds.remove(idOf(entry.item))
    }

    private suspend fun refresh() {
        try {
            choosing.withLock { prepare() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error("Failed to find out what is left to {}", name, e)
        }
    }

    /** Lists the items again when that is necessary. Returns false when none of them may be processed. */
    private suspend fun prepare(): Boolean {
        if (!isEnabled()) {
            listedChange = null
            setEntries(emptyMap())
            return false
        }
        val latest = changes.value
        if (listedChange != latest && (!remaining.hasNext() || listedAt.elapsedNow() >= minListInterval)) {
            val known = entries
            val found = findAll().filterNot { isSkipped(idOf(it)) }.associateByTo(LinkedHashMap<Any, T>(), idOf)
            // Those that failed come last, so that they don't keep the others from their turn when they fail again.
            synchronized(stateLock) { failedIds.toList() }.forEach { id -> found.remove(id)?.let { found[id] = it } }
            setEntries(
                found.mapValues { (id, item) ->
                    val old = known[id]
                    val isKnown = old != null && old.item == item && synchronized(stateLock) { old.check == Check.PENDING }
                    Entry(item, amountOf(item), if (isKnown) Check.PENDING else Check.UNKNOWN)
                },
            )
            listedChange = latest
            listedAt = TimeSource.Monotonic.markNow()
        }
        val newObstacle = findObstacle()
        change { obstacle = newObstacle }
        return newObstacle == null
    }

    private fun setEntries(newEntries: Map<Any, Entry<T>>) {
        change {
            entries = newEntries
            retryAt = null
        }
        remaining = newEntries.values.iterator()
        listings.value = newEntries.values.toList()
    }

    private fun isSkipped(id: Any): Boolean {
        if (!active.containsKey(id)) return false
        skipped += id
        // It can have been finished before it was marked.
        return active.containsKey(id)
    }

    /** Finds out how many of the [listed] ones have to be processed, without those that a worker looked at already. */
    private suspend fun measure(listed: List<Entry<T>>) {
        listed.forEachIndexed { index, entry ->
            currentCoroutineContext().ensureActive()
            if (synchronized(stateLock) { entry.check != Check.UNKNOWN }) return@forEachIndexed
            // The worker that comes to it logs the reason.
            val isPending = runCatching { isPending(entry.item) }.getOrDefault(true)
            synchronized(stateLock) {
                if (entry.check == Check.UNKNOWN) {
                    if (isPending) {
                        entry.check = Check.PENDING
                    } else {
                        markDone(entry)
                    }
                }
            }
            if (index % CHECKS_PER_UPDATE == CHECKS_PER_UPDATE - 1) change()
        }
        change { if (listed.isNotEmpty()) isMeasured = true }
    }

    /** Tells others about the new state, in the order of the changes. */
    private fun change(
        result: Boolean? = null,
        file: MediaLinkId? = null,
        block: () -> Unit = {},
    ) = synchronized(stateLock) {
        block()
        meter.update(
            left = active.values.sumOf { it.amount - it.counted } +
                entries.values.sumOf { if (it.check == Check.PENDING) it.amount else 0 },
            current = current.map { (name) -> name },
            currentFiles = current.mapNotNull { (_, id) -> id },
            waiting = obstacle ?: retryAt?.let { ActivityWaitingReason.SCHEDULE },
            waitingUntil = retryAt.takeIf { obstacle == null },
            isTotalKnown = isMeasured,
            // The files of an item can all be counted before it is finished.
            canFindMore = active.isNotEmpty() || entries.values.any { it.check == Check.UNKNOWN },
            result = result,
            file = file,
        )
    }
}
