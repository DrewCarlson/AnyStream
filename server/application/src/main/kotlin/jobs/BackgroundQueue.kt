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

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val CHECK_INTERVAL = 15.minutes

/** Then the reason is probably not the item, like a full disk. */
private const val MAX_FAILURES = 3

/**
 * Gives several workers something to do without letting them wait for each other. What is new comes before the rest.
 *
 * @param name What the workers do, for the log.
 * @param idOf Items with the same id are never processed at the same time.
 * @param findAll What may have to be done, in this order.
 * @param isPending Checked right before an item is processed, for what takes too long to find out for all of them.
 */
internal class BackgroundQueue<T : Any>(
    private val name: String,
    private val idOf: (T) -> Any,
    private val findAll: suspend () -> List<T>,
    private val isEnabled: suspend () -> Boolean,
    private val isPending: (T) -> Boolean = { true },
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** Increased when there may be something new to do. */
    private val changes = MutableStateFlow(0L)

    /** The ids of what is processed at the moment. */
    private val active: MutableSet<Any> = ConcurrentHashMap.newKeySet()

    /** Those that were passed over because they are [active], and may have changed meanwhile. */
    private val skipped: MutableSet<Any> = ConcurrentHashMap.newKeySet()

    /** Only one worker at a time chooses its next item. */
    private val choosing = Mutex()

    /** What is left of the items that were found after change [listedChange]. */
    private var remaining = emptyList<T>().iterator()
    private var listedChange: Long? = null
    private var listedAt = TimeSource.Monotonic.markNow()

    /** How many items in a row failed. */
    private val failures = AtomicInteger()

    /** Large libraries aren't listed again for each new file while there is something left to do. */
    var minListInterval = 10.seconds

    fun wakeUp() = changes.update { it + 1 }

    fun isActive(id: Any): Boolean = id in active

    /** While no worker can start with something. */
    suspend fun <R> whileChoosing(block: suspend () -> R): R = choosing.withLock { block() }

    /** Lets [workers] call [processNext] until it returns false, and again when there is something new. */
    suspend fun run(
        workers: Int,
        processNext: suspend () -> Boolean,
    ) = coroutineScope {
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

    /** The remaining items would fail as well then, and are tried again later. */
    private suspend fun hasTooManyFailures(): Boolean {
        if (failures.incrementAndGet() < MAX_FAILURES) return false
        failures.set(0)
        choosing.withLock { remaining = emptyList<T>().iterator() }
        return true
    }

    /**
     * Returns false when there is nothing left to do.
     *
     * @param findUrgent What comes before everything else, also when the queue isn't enabled.
     */
    suspend fun processNext(
        findUrgent: suspend () -> T? = { null },
        process: suspend (T) -> Unit,
    ): Boolean {
        val item = choosing.withLock { (findUrgent() ?: findNext())?.also { active += idOf(it) } } ?: return false
        val id = idOf(item)
        try {
            process(item)
        } finally {
            active -= id
            if (skipped.remove(id)) wakeUp()
        }
        return true
    }

    private suspend fun findNext(): T? {
        if (!isEnabled()) return null
        while (true) {
            val change = changes.value
            if (listedChange != change && (!remaining.hasNext() || listedAt.elapsedNow() >= minListInterval)) {
                remaining = findAll().iterator()
                listedChange = change
                listedAt = TimeSource.Monotonic.markNow()
            }
            for (item in remaining) {
                if (!isSkipped(item) && isPending(item)) return item
            }
            if (listedChange == changes.value) return null
        }
    }

    private fun isSkipped(item: T): Boolean {
        val id = idOf(item)
        if (id !in active) return false
        skipped += id
        // It can have been finished before it was marked.
        return id in active
    }
}
