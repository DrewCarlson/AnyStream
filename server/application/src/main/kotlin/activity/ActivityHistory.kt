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

import anystream.db.ActivityHistoryDao
import anystream.di.ServerScope
import anystream.models.api.ActivityHistoryEntry
import anystream.models.api.ActivityHistoryPage
import anystream.models.api.ActivityItem
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

private const val PAGE_SIZE = 20

/** Work that belongs together for longer gets another entry. */
internal val MAX_BATCH_TIME = 1.days

/** Finished work, with one entry for everything that was done in a row. */
@SingleIn(ServerScope::class)
@Inject
class ActivityHistory(
    private val dao: ActivityHistoryDao,
) {
    /** The last entry of each kind of work that starts by itself, which can still continue. */
    private val automatic = mutableMapOf<String, ActivityHistoryEntry>()
    private val lock = Mutex()
    private val lastChange = MutableStateFlow<Instant?>(null)

    /** When an entry was added or changed, null when that didn't happen since the server was started. */
    val changedAt: StateFlow<Instant?> = lastChange.asStateFlow()

    suspend fun find(before: Long? = null): ActivityHistoryPage {
        val entries = dao.find(PAGE_SIZE + 1, before)
        return ActivityHistoryPage(
            entries = entries.take(PAGE_SIZE),
            nextBefore = entries.takeIf { it.size > PAGE_SIZE }?.get(PAGE_SIZE - 1)?.id,
        )
    }

    /** Those of an entry in the order in which they are shown. */
    suspend fun findItems(id: Long): List<ActivityItem> = dao.findItems(id).inOrder()

    suspend fun add(
        entry: ActivityHistoryEntry,
        items: List<ActivityItem> = emptyList(),
    ) {
        lock.withLock {
            dao.add(entry, items = items)
            onChanged()
        }
    }

    /** Adds the numbers and [items] of [entry] to those of the last one with the same [key], when it ended at most [maxPause] before. */
    internal suspend fun addAutomatic(
        key: String,
        entry: ActivityHistoryEntry,
        maxPause: Duration,
        items: List<ActivityItem> = emptyList(),
    ) {
        lock.withLock {
            val last = automatic.remove(key)?.takeIf {
                it.result == entry.result &&
                    entry.startedAt - it.finishedAt <= maxPause &&
                    entry.finishedAt - it.startedAt <= MAX_BATCH_TIME
            }
            val all = last?.plus(entry) ?: entry
            automatic[key] = all.copy(id = dao.add(all, replacedId = last?.id, items))
            onChanged()
        }
    }

    /** Each change has another time, also when the clock was set back. */
    private fun onChanged() {
        val now = Clock.System.now()
        lastChange.update { last -> if (last == null) now else maxOf(now, last + 1.milliseconds) }
    }
}

private fun ActivityHistoryEntry.plus(next: ActivityHistoryEntry): ActivityHistoryEntry =
    copy(
        libraryName = next.libraryName,
        done = done + next.done,
        added = added + next.added,
        updated = updated + next.updated,
        removed = removed + next.removed,
        failed = failed + next.failed,
        finishedAt = next.finishedAt,
    )
