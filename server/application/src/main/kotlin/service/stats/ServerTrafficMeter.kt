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
package anystream.service.stats

import anystream.di.ServerScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.util.concurrent.atomic.AtomicLong

/**
 * Tracks bytes moving through the Ktor HTTP pipeline for this server process.
 * Counters are monotonic; rate computation is the caller's responsibility.
 */
@SingleIn(ServerScope::class)
@Inject
class ServerTrafficMeter {
    private val rxTotal = AtomicLong()
    private val txTotal = AtomicLong()

    fun addReceived(bytes: Long) {
        if (bytes > 0) rxTotal.addAndGet(bytes)
    }

    fun addSent(bytes: Long) {
        if (bytes > 0) txTotal.addAndGet(bytes)
    }

    /** Snapshot of total bytes observed since process start. */
    fun totals(): Totals = Totals(rxTotal.get(), txTotal.get())

    data class Totals(
        val receivedBytes: Long,
        val sentBytes: Long,
    )
}
