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
package anystream.acquisition.decision

import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

private const val DEFAULT_RATIO = 1.0
private val DEFAULT_TIME = 7.days

/** What users set for a provider or client. */
data class SeedingTarget(
    val ratio: Double? = null,
    val time: Duration? = null,
    /** Otherwise reaching one of the two is enough. */
    val needsBoth: Boolean = false,
) {
    val isSet: Boolean get() = ratio != null || time != null
}

/** What the site asks for, stated by the release. */
data class SeedingMinimum(
    val ratio: Double? = null,
    val time: Duration? = null,
) {
    val isSet: Boolean get() = ratio != null || time != null
}

/** How long a finished torrent stays in the client. */
data class SeedingGoal(
    /** Null when only the [minimum] is known. */
    val target: SeedingTarget?,
    val minimum: SeedingMinimum = SeedingMinimum(),
) {
    /** Null stands for a value that the client doesn't know, which never reaches anything. */
    fun isReached(
        ratio: Double?,
        seeded: Duration?,
    ): Boolean = isTargetReached(ratio, seeded) && isMinimumReached(ratio, seeded)

    private fun isTargetReached(
        ratio: Double?,
        seeded: Duration?,
    ): Boolean {
        if (target == null) return true
        val reached = listOfNotNull(
            target.ratio?.let { ratio != null && ratio >= it },
            target.time?.let { seeded != null && seeded >= it },
        )
        return if (target.needsBoth) reached.all { it } else reached.any { it }
    }

    /** The time counts, and the ratio only without one. */
    private fun isMinimumReached(
        ratio: Double?,
        seeded: Duration?,
    ): Boolean =
        when {
            minimum.time != null -> seeded != null && seeded >= minimum.time
            minimum.ratio != null -> ratio != null && ratio >= minimum.ratio
            else -> true
        }
}

/**
 * Null for torrents that are never removed automatically: those of private trackers without any known goal, since it
 * could cost the user their account there.
 */
fun findSeedingGoal(
    provider: SeedingTarget?,
    /** The one of the provider for whole seasons, which take longer. */
    providerForPacks: SeedingTarget?,
    /** The one of the client, for torrents of public trackers. */
    client: SeedingTarget?,
    minimum: SeedingMinimum,
    isPack: Boolean,
    /** Null when the client doesn't say it, which counts as private. */
    isPrivate: Boolean?,
): SeedingGoal? {
    val target = providerForPacks?.takeIf { isPack && it.isSet } ?: provider?.takeIf { it.isSet }
    return when {
        target != null -> SeedingGoal(target, minimum)
        isPrivate == false -> SeedingGoal(client?.takeIf { it.isSet } ?: SeedingTarget(DEFAULT_RATIO, DEFAULT_TIME), minimum)
        minimum.isSet -> SeedingGoal(null, minimum)
        else -> null
    }
}

/** From the columns and settings, which have minutes. Null when nothing is set. */
fun seedingTargetOf(
    ratio: Double?,
    minutes: Int?,
    needsBoth: Boolean = false,
): SeedingTarget? = SeedingTarget(ratio, minutes?.minutes, needsBoth).takeIf { it.isSet }
