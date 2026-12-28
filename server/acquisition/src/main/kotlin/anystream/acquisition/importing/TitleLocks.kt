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

import anystream.di.ServerScope
import anystream.models.MetadataId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration

/** Files of a movie or show are only changed by one import or restore at a time. */
@SingleIn(ServerScope::class)
@Inject
class TitleLocks {
    private val locks = ConcurrentHashMap<MetadataId, Mutex>()
    private val choices = ConcurrentHashMap<MetadataId, Mutex>()

    suspend fun <T> withLock(
        titleId: MetadataId,
        action: suspend () -> T,
    ): T = find(titleId).withLock { action() }

    /** Null without calling the [action] when something else has the title for longer than [maxWait]. */
    suspend fun <T : Any> withLockWithin(
        titleId: MetadataId,
        maxWait: Duration,
        action: suspend () -> T,
    ): T? {
        val lock = find(titleId)
        // Not from the result, which is also null when the time ends right after it was locked.
        var isLocked = false
        try {
            withTimeoutOrNull(maxWait) {
                lock.lock()
                isLocked = true
            }
            return if (isLocked) action() else null
        } finally {
            if (isLocked) lock.unlock()
        }
    }

    /**
     * Only for a moment, as people wait for it: while a person chooses a file, and while an import looks for the last time whether it
     * may replace one and moves it away. The import can have the title locked by [withLock] before, but never afterwards.
     */
    suspend fun <T> withChoices(
        titleId: MetadataId,
        action: suspend () -> T,
    ): T = choices.computeIfAbsent(titleId) { Mutex() }.withLock { action() }

    private fun find(titleId: MetadataId): Mutex = locks.computeIfAbsent(titleId) { Mutex() }
}
