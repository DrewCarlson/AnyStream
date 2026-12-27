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
package anystream.acquisition.provider

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

/** Lets one request at a time through to each host, with some time between them. */
internal class HostGates(
    private val clock: Clock,
) {
    private class Gate {
        val mutex = Mutex()
        var lastRequestAt: Instant? = null
    }

    private val gates = ConcurrentHashMap<String, Gate>()

    /** @param check throws when it isn't allowed anymore after the waiting for others. */
    suspend fun <T> pass(
        host: String,
        spacing: Duration,
        check: suspend () -> Unit = {},
        request: suspend () -> T,
    ): T {
        val gate = gates.computeIfAbsent(host) { Gate() }
        return gate.mutex.withLock {
            check()
            gate.lastRequestAt?.let { delay((it + spacing - clock.now()).coerceIn(Duration.ZERO, spacing)) }
            try {
                request()
            } finally {
                gate.lastRequestAt = clock.now()
            }
        }
    }
}
