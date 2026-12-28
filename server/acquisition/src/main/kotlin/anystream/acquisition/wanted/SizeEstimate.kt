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
package anystream.acquisition.wanted

import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.decision.defaultSizeLimits
import anystream.acquisition.decision.sizeRangeOf
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** For movies whose length isn't known. */
private val USUAL_RUNTIME = 110.minutes

/** The same for episodes. */
val USUAL_EPISODE_RUNTIME = 45.minutes

/** Roughly how large a movie or episode is that meets the target of the profile. */
fun QualityProfile.estimateBytes(
    runtime: Duration?,
    usual: Duration = USUAL_RUNTIME,
): Long {
    val length = runtime?.takeIf { it.isPositive() } ?: usual
    val withSizes = if (sizes.isEmpty()) copy(sizes = defaultSizeLimits()) else this
    return tiers
        .getOrNull(targetTier ?: 0)
        ?.qualities
        .orEmpty()
        .mapNotNull { withSizes.sizeRangeOf(it, length)?.preferred }
        .maxOrNull() ?: 0
}
