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

import anystream.acquisition.release.HdrKind
import anystream.acquisition.release.Quality
import anystream.acquisition.release.QualityModifier
import anystream.acquisition.release.ReleaseSource
import anystream.acquisition.release.Resolution
import anystream.models.QualityProfileId

/** What the form of a profile offers as resolutions, the best one first. */
enum class ResolutionClass(
    internal val resolutions: List<Resolution?>,
) {
    P2160(listOf(Resolution.P2160)),
    P1080(listOf(Resolution.P1080)),
    P720(listOf(Resolution.P720)),

    /** Many of these don't state a resolution. */
    SD(listOf(null, Resolution.P480, Resolution.P576)),
}

private val WEB_AND_DISC = listOf(ReleaseSource.WEB_DL, ReleaseSource.WEB_RIP, ReleaseSource.BLURAY)

/**
 * The tiers of a profile that accepts [classes]. Files from the web and from a disc are equally good, recordings from TV
 * come after them. All kinds of SD are one tier.
 */
fun qualityTiers(
    classes: Set<ResolutionClass>,
    hasRemux: Boolean = false,
): List<QualityTier> =
    classes.sorted().flatMap { resolutionClass ->
        if (resolutionClass == ResolutionClass.SD) {
            listOf(tierOf(resolutionClass.resolutions, WEB_AND_DISC + ReleaseSource.DVD + ReleaseSource.TV))
        } else {
            val remux = resolutionClass.resolutions.map { Quality(it, ReleaseSource.BLURAY, QualityModifier.REMUX) }
            val best = tierOf(resolutionClass.resolutions, WEB_AND_DISC)
            listOf(
                // There are hardly any in 720p.
                if (hasRemux && resolutionClass != ResolutionClass.P720) QualityTier(best.qualities + remux) else best,
                tierOf(resolutionClass.resolutions, listOf(ReleaseSource.TV)),
            )
        }
    }

private fun tierOf(
    resolutions: List<Resolution?>,
    sources: List<ReleaseSource>,
): QualityTier = QualityTier(resolutions.flatMapTo(mutableSetOf()) { resolution -> sources.map { Quality(resolution, it) } })

/** The colors are only right on devices with Dolby Vision. */
val avoidDolbyVisionOnly = Preference(
    conditions = listOf(PreferenceCondition.OfHdr(setOf(HdrKind.DOLBY_VISION), isWithoutFallback = true)),
    effect = PreferenceEffect.AVOID,
    points = -50,
)

/** The profiles that a new server has. Its first migration stores the same ones. */
val includedProfiles: List<QualityProfile> = listOf(
    includedProfile(1, "1080p", setOf(ResolutionClass.P1080, ResolutionClass.P720), isDefault = true),
    includedProfile(2, "4K", setOf(ResolutionClass.P2160, ResolutionClass.P1080)),
    includedProfile(3, "720p", setOf(ResolutionClass.P720)),
    includedProfile(4, "Any", ResolutionClass.entries.toSet(), hasRemux = true, targetTier = null),
)

private fun includedProfile(
    number: Int,
    name: String,
    classes: Set<ResolutionClass>,
    isDefault: Boolean = false,
    hasRemux: Boolean = false,
    targetTier: Int? = 0,
): QualityProfile =
    QualityProfile(
        id = QualityProfileId(number.toString().padStart(24, '0')),
        name = name,
        isDefault = isDefault,
        tiers = qualityTiers(classes, hasRemux),
        targetTier = targetTier,
        sizes = defaultSizeLimits(),
        preferences = listOf(avoidDolbyVisionOnly),
    )
