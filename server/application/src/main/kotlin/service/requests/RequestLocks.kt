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
package anystream.service.requests

import anystream.di.ServerScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.ConcurrentHashMap

/**
 * Only one coroutine at a time prepares, grants or follows a request. It's locked before a decision about its title, and never the
 * other way around. Saying no doesn't need it, so that nobody waits for a slow import.
 */
@SingleIn(ServerScope::class)
@Inject
class RequestLocks {
    private val locks = ConcurrentHashMap<Int, Mutex>()

    /** @return false when somebody else is busy with the request. Nothing is done then. */
    suspend fun tryWithLock(
        id: Int,
        action: suspend () -> Unit,
    ): Boolean {
        val lock = locks.computeIfAbsent(id) { Mutex() }
        if (!lock.tryLock()) return false
        try {
            action()
        } finally {
            lock.unlock()
        }
        return true
    }

    /** Must not be called inside of another one. */
    suspend fun <T> withLocks(
        ids: Collection<Int>,
        action: suspend () -> T,
    ): T {
        // Always in the same order, so that two of them never wait for each other.
        val needed = ids.distinct().sorted().map { id -> locks.computeIfAbsent(id) { Mutex() } }
        val held = mutableListOf<Mutex>()
        try {
            needed.forEach {
                it.lock()
                held += it
            }
            return action()
        } finally {
            held.asReversed().forEach { it.unlock() }
        }
    }
}
