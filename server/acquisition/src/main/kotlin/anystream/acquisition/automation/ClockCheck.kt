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
package anystream.acquisition.automation

import anystream.di.ServerScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Time zones and answers from a cache can't make such a difference. */
private val TOLERANCE = 1.days

/** Whether the clock of the server is right, as nothing may start by itself with a wrong one. */
@SingleIn(ServerScope::class)
@Inject
class ClockCheck(
    private val clock: Clock,
) {
    private class Report(
        val time: Instant,
        val receivedAt: TimeMark,
        val wasDifferent: Boolean,
    )

    /** The last one of each server. */
    private val reports = ConcurrentHashMap<String, Report>()

    /**
     * Whether others say something else than the clock and none of them agrees with it, as a single one can be wrong itself.
     * Also false again as soon as somebody has corrected the clock, since nothing asks another server until then.
     */
    val isWrong: Boolean
        get() {
            val (different, same) = reports.values.partition { isDifferent(it.time + it.receivedAt.elapsedNow()) }
            // One that agreed before says nothing anymore: the time since then isn't counted while the computer sleeps.
            return same.isEmpty() && different.any { it.wasDifferent }
        }

    /**
     * @param host the server that says it.
     * @param time from an answer that has just arrived.
     */
    fun report(
        host: String,
        time: Instant,
    ) {
        reports[host] = Report(time, TimeSource.Monotonic.markNow(), isDifferent(time))
    }

    private fun isDifferent(time: Instant): Boolean {
        val difference: Duration = time - clock.now()
        return difference.absoluteValue > TOLERANCE
    }
}
