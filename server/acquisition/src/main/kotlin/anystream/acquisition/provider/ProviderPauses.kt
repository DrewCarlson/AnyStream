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

import anystream.models.ProviderProblem
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseProviderStatusRow
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** After one failure more each time. */
private val PAUSES = listOf(1.minutes, 5.minutes, 15.minutes, 30.minutes, 1.hours, 3.hours, 6.hours, 12.hours, 24.hours)

/** Also when a site asks for more, which could be a mistake. */
private val LONGEST_PAUSE = PAUSES.last()
private val PAUSE_FOR_LIMIT = 1.hours

/** The network of the server is often not ready when it starts. */
private val START_TIME = 15.minutes
private val PAUSE_AFTER_START = 5.minutes
private val ATTENTION_AFTER = 6.hours

/** @param isOffline whether the server itself seems to have no connection. */
internal fun ReleaseProviderStatusRow?.afterFailure(
    id: ReleaseProviderId,
    problem: ReleaseProviderProblem,
    retryAfterSeconds: Long?,
    now: Instant,
    startedAt: Instant,
    isOffline: Boolean,
): ReleaseProviderStatusRow {
    val isOutage = problem != ReleaseProviderProblem.LIMIT_REACHED && problem != ReleaseProviderProblem.LOGIN_REFUSED
    val present = this?.failureLevel ?: 0
    val level = when {
        !isOutage -> present
        isOffline -> present.coerceAtLeast(1)
        else -> (present + 1).coerceAtMost(PAUSES.size)
    }
    val asked = retryAfterSeconds?.seconds
    val pause = when {
        problem == ReleaseProviderProblem.LOGIN_REFUSED -> null
        !isOutage -> asked ?: PAUSE_FOR_LIMIT
        else -> maxOf(findPause(level, isStarting = now - startedAt < START_TIME), asked ?: Duration.ZERO)
    }
    return ReleaseProviderStatusRow(
        providerId = id,
        problem = problem.toModel(),
        failedAt = now,
        failingAt = this?.failingAt ?: now,
        succeededAt = this?.succeededAt,
        failureLevel = level,
        retryAt = pause?.let { now + it.coerceAtMost(LONGEST_PAUSE) },
    )
}

private fun findPause(
    level: Int,
    isStarting: Boolean,
): Duration = PAUSES[level - 1].coerceAtMost(if (isStarting) PAUSE_AFTER_START else LONGEST_PAUSE)

internal fun ReleaseProviderStatusRow?.afterSuccess(
    id: ReleaseProviderId,
    now: Instant,
): ReleaseProviderStatusRow =
    ReleaseProviderStatusRow(
        providerId = id,
        problem = null,
        failedAt = this?.failedAt,
        failingAt = null,
        succeededAt = now,
        failureLevel = ((this?.failureLevel ?: 0) - 1).coerceAtLeast(0),
        retryAt = null,
    )

/** Why a site isn't asked. */
internal class ProviderPause(
    val problem: ProviderProblem,
    /** Null until somebody changes the settings. */
    val until: Instant?,
)

internal fun ReleaseProviderStatusRow.findPause(now: Instant): ProviderPause? {
    val problem = problem ?: return null
    if (problem == ProviderProblem.LOGIN_REFUSED) return ProviderPause(problem, until = null)
    // The clock could have been wrong.
    return retryAt?.takeIf { it > now && it <= now + LONGEST_PAUSE }?.let { ProviderPause(problem, it) }
}

internal fun ReleaseProviderStatusRow.needsAttention(now: Instant): Boolean {
    val since = failingAt
    return problem == ProviderProblem.LOGIN_REFUSED || (problem != null && since != null && since <= now - ATTENTION_AFTER)
}
