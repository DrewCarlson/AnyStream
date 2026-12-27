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

import anystream.acquisition.release.Quality
import anystream.acquisition.release.QualityModifier
import anystream.acquisition.release.Resolution
import kotlin.time.Duration
import kotlin.time.DurationUnit

private const val BYTES_PER_MB = 1_000_000.0

enum class SizeFit { TOO_SMALL, FITS, TOO_LARGE }

/** The bytes that a video of a certain length may have. */
data class SizeRange(
    val minimum: Long,
    val preferred: Long,
    val maximum: Long?,
) {
    fun fit(bytes: Long): SizeFit =
        when {
            bytes < minimum -> SizeFit.TOO_SMALL
            maximum != null && bytes > maximum -> SizeFit.TOO_LARGE
            else -> SizeFit.FITS
        }
}

/** Null when the profile has no limits for it. */
fun QualityProfile.sizeLimitOf(quality: Quality): SizeLimit? {
    // Discs and raw streams aren't compressed again either.
    val isRemux = quality.modifier != QualityModifier.NONE
    val limits = sizes.filter { it.resolution == quality.resolution }
    return limits.firstOrNull { it.isRemux == isRemux } ?: limits.firstOrNull()
}

/** For a [runtime] of all videos together. Null when that isn't known, or the profile has no limits. */
fun QualityProfile.sizeRangeOf(
    quality: Quality,
    runtime: Duration?,
): SizeRange? {
    val minutes = runtime?.toDouble(DurationUnit.MINUTES)?.takeIf { it > 0 } ?: return null
    return sizeLimitOf(quality)?.run {
        SizeRange(
            minimum = (minimum * minutes * BYTES_PER_MB).toLong(),
            preferred = (preferred * minutes * BYTES_PER_MB).toLong(),
            maximum = maximum?.let { (it * minutes * BYTES_PER_MB).toLong() },
        )
    }
}

/** What a user can choose instead of own numbers. */
enum class SizeScale(
    internal val factor: Double,
) {
    SMALL(0.5),
    NORMAL(1.0),
    LARGE(2.0),
}

/** The minimum is the same for all, since it's there to find fakes. */
fun defaultSizeLimits(scale: SizeScale = SizeScale.NORMAL): List<SizeLimit> {
    fun limit(
        resolution: Resolution?,
        minimum: Double,
        preferred: Double,
        maximum: Double,
        isRemux: Boolean = false,
    ): SizeLimit =
        SizeLimit(
            resolution = resolution,
            isRemux = isRemux,
            minimum = minimum,
            // The video of a remux is what it is.
            preferred = if (isRemux) preferred else preferred * scale.factor,
            maximum = if (isRemux) maximum else maximum * scale.factor,
        )

    return listOf(
        limit(null, 2.0, 8.0, 25.0),
        limit(Resolution.P480, 2.0, 8.0, 25.0),
        limit(Resolution.P576, 2.0, 8.0, 25.0),
        limit(Resolution.P720, 4.0, 20.0, 60.0),
        limit(Resolution.P1080, 6.0, 45.0, 150.0),
        limit(Resolution.P1080, 80.0, 200.0, 400.0, isRemux = true),
        limit(Resolution.P2160, 15.0, 120.0, 400.0),
        limit(Resolution.P2160, 200.0, 450.0, 1_000.0, isRemux = true),
    )
}
