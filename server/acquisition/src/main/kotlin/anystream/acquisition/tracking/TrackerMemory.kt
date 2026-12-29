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
package anystream.acquisition.tracking

import anystream.models.AcquisitionId
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** More can only pass between two answers when the computer slept, or its clock was changed. */
private val MAX_STEP = 5.minutes

/** A client that has just started doesn't have all of its downloads yet. */
private const val MIN_ABSENCES = 2
private val MIN_ABSENCE = 1.minutes
private const val MAX_WAIT_MINUTES = 60

/** What only counts while the server runs and the client answers. It starts anew after a restart. */
internal class TrackerMemory(
    private val clock: Clock,
) {
    private class Absence(
        val since: Instant,
        val count: Int,
    )

    private class Attempts(
        val count: Int,
        val next: Instant,
    )

    private val activities = ConcurrentHashMap<AcquisitionId, String>()
    private val seen = ConcurrentHashMap<AcquisitionId, Instant>()
    private val absences = ConcurrentHashMap<AcquisitionId, Absence>()
    private val attempts = ConcurrentHashMap<AcquisitionId, Attempts>()

    /** The client has it. Returns the time since it was there the last time, without any that nobody looked. */
    fun countPresent(id: AcquisitionId): Duration {
        absences -= id
        val now = clock.now()
        val last = seen.put(id, now) ?: return Duration.ZERO
        return (now - last).coerceIn(Duration.ZERO, MAX_STEP)
    }

    /** Whether the client says something else about its work than before. The first time counts as well, as nobody knows it then. */
    fun hasNewActivity(
        id: AcquisitionId,
        activity: String,
    ): Boolean = activities.put(id, activity) != activity

    /** The client answered without it. Returns whether that was so often enough to be sure that it's gone. */
    fun countAbsent(id: AcquisitionId): Boolean {
        seen -= id
        val now = clock.now()
        val last = absences[id]
        val absence = Absence(since = minOf(last?.since ?: now, now), count = (last?.count ?: 0) + 1)
        absences[id] = absence
        return absence.count >= MIN_ABSENCES && now - absence.since >= MIN_ABSENCE
    }

    /** The client couldn't be asked. */
    fun countNothing(id: AcquisitionId) {
        seen -= id
        absences -= id
    }

    fun canTry(id: AcquisitionId): Boolean {
        val left = (attempts[id] ?: return true).next - clock.now()
        // It's only longer when the clock was set back.
        return left <= Duration.ZERO || left > MAX_WAIT_MINUTES.minutes
    }

    /**
     * The next one has to wait, longer each time.
     *
     * @return how many there were.
     */
    fun countAttempt(id: AcquisitionId): Int {
        val count = attempts[id]?.count ?: 0
        val wait = (1 shl count.coerceAtMost(6)).coerceAtMost(MAX_WAIT_MINUTES).minutes
        attempts[id] = Attempts(count + 1, clock.now() + wait)
        return count + 1
    }

    /** Something new was begun. */
    fun forgetAttempts(id: AcquisitionId) {
        attempts -= id
    }

    fun keepOnly(ids: Set<AcquisitionId>) {
        listOf(activities, seen, absences, attempts).forEach { it.keys.retainAll(ids) }
    }
}
