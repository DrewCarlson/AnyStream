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

/** Roughly how large a movie is that meets the target of the profile. */
fun QualityProfile.estimateBytes(runtime: Duration?): Long {
    val length = runtime?.takeIf { it.isPositive() } ?: USUAL_RUNTIME
    val withSizes = if (sizes.isEmpty()) copy(sizes = defaultSizeLimits()) else this
    return tiers
        .getOrNull(targetTier ?: 0)
        ?.qualities
        .orEmpty()
        .mapNotNull { withSizes.sizeRangeOf(it, length)?.preferred }
        .maxOrNull() ?: 0
}
