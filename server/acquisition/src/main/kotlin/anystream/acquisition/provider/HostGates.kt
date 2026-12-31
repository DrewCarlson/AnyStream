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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

/**
 * Lets one request at a time through to each host, with some time between them. Requests in the background wait for all that
 * somebody waits for. One of them that takes long doesn't hold up a person either, so there can be two at the same time.
 */
internal class HostGates(
    private val clock: Clock,
) {
    private class Gate {
        val people = Mutex()
        val background = Mutex()

        /** How many requests of people are waiting or running. */
        val urgentCount = MutableStateFlow(0)
        var lastRequestAt: Instant? = null
    }

    private val gates = ConcurrentHashMap<String, Gate>()

    /**
     * @param isAlone for an account that is asked nothing else meanwhile, so that a password that was refused isn't sent again.
     * @param check throws when it isn't allowed anymore after the waiting for others.
     */
    suspend fun <T> pass(
        host: String,
        spacing: Duration,
        isInBackground: Boolean = false,
        isAlone: Boolean = false,
        check: suspend () -> Unit = {},
        request: suspend () -> T,
    ): T {
        val gate = gates.computeIfAbsent(host) { Gate() }
        if (isInBackground) {
            return gate.background.withLock {
                do {
                    gate.waitForPeople(spacing, check)
                } while (isAlone && !gate.people.tryLock())
                try {
                    // A person can have been faster.
                    if (isAlone) check()
                    gate.finish(request)
                } finally {
                    if (isAlone) gate.people.unlock()
                }
            }
        }
        gate.urgentCount.update { it + 1 }
        return try {
            gate.people.withLock {
                check()
                delay(gate.findDelay(spacing))
                synchronized(gate) { gate.lastRequestAt = clock.now() }
                gate.finish(request)
            }
        } finally {
            gate.urgentCount.update { it - 1 }
        }
    }

    private suspend fun Gate.waitForPeople(
        spacing: Duration,
        check: suspend () -> Unit,
    ) {
        do {
            urgentCount.first { it == 0 }
            check()
            delay(findDelay(spacing))
        } while (!startInBackground())
    }

    /** False when a person has come meanwhile. */
    private fun Gate.startInBackground(): Boolean =
        synchronized(this) {
            val isFree = urgentCount.value == 0
            if (isFree) lastRequestAt = clock.now()
            isFree
        }

    private fun Gate.findDelay(spacing: Duration): Duration {
        val last = synchronized(this) { lastRequestAt } ?: return Duration.ZERO
        return (last + spacing - clock.now()).coerceIn(Duration.ZERO, spacing)
    }

    private suspend fun <T> Gate.finish(request: suspend () -> T): T =
        try {
            request()
        } finally {
            synchronized(this) { lastRequestAt = clock.now() }
        }
}
