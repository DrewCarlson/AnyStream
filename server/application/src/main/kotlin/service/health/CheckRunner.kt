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
package anystream.service.health

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration

/**
 * Runs checks that can hang without an end, like looking into the folder of a network drive that is gone.
 * Such a check isn't started a second time, so it never needs more than one thread.
 */
class CheckRunner(
    private val scope: CoroutineScope,
    private val timeout: Duration,
) {
    private val running = ConcurrentHashMap<String, Deferred<Result<*>>>()

    /** Returns null when there is no result in time. */
    suspend fun <T> run(
        id: String,
        check: suspend () -> T,
    ): Result<T>? {
        val result = running.computeIfAbsent(id) { scope.async { runCatching { check() } } }
        // Can have ended already, a new entry is kept.
        result.invokeOnCompletion { running.remove(id, result) }
        @Suppress("UNCHECKED_CAST")
        return withTimeoutOrNull(timeout) { result.await() } as Result<T>?
    }
}
