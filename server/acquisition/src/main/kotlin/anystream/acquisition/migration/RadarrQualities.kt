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
package anystream.acquisition.migration

import anystream.acquisition.release.Quality
import anystream.acquisition.release.QualityModifier
import anystream.acquisition.release.ReleaseSource
import anystream.acquisition.release.Resolution

/** Recordings from a cinema and the like don't have a quality for each resolution. */
private val ANY_RESOLUTION = listOf(null) + Resolution.entries

/**
 * What releases of each quality can state, the most exact one first. Many in SD don't state a resolution, and one without it is
 * only accepted when a profile says so.
 */
internal val radarrQualities: Map<Int, Set<Quality>> = mapOf(
    1 to qualitiesOf(ReleaseSource.TV, SD),
    2 to qualitiesOf(ReleaseSource.DVD, listOf(null, Resolution.P480, Resolution.P576)),
    3 to qualitiesOf(ReleaseSource.WEB_DL, Resolution.P1080),
    4 to qualitiesOf(ReleaseSource.TV, Resolution.P720),
    5 to qualitiesOf(ReleaseSource.WEB_DL, Resolution.P720),
    6 to qualitiesOf(ReleaseSource.BLURAY, Resolution.P720),
    7 to qualitiesOf(ReleaseSource.BLURAY, Resolution.P1080),
    8 to qualitiesOf(ReleaseSource.WEB_DL, SD),
    9 to qualitiesOf(ReleaseSource.TV, Resolution.P1080),
    10 to qualitiesOf(ReleaseSource.TV, listOf(Resolution.P1080, null, Resolution.P720, Resolution.P2160), QualityModifier.RAW),
    12 to qualitiesOf(ReleaseSource.WEB_RIP, SD),
    14 to qualitiesOf(ReleaseSource.WEB_RIP, Resolution.P720),
    15 to qualitiesOf(ReleaseSource.WEB_RIP, Resolution.P1080),
    16 to qualitiesOf(ReleaseSource.TV, Resolution.P2160),
    17 to qualitiesOf(ReleaseSource.WEB_RIP, Resolution.P2160),
    18 to qualitiesOf(ReleaseSource.WEB_DL, Resolution.P2160),
    19 to qualitiesOf(ReleaseSource.BLURAY, Resolution.P2160),
    20 to qualitiesOf(ReleaseSource.BLURAY, listOf(Resolution.P480, null)),
    21 to qualitiesOf(ReleaseSource.BLURAY, Resolution.P576),
    22 to qualitiesOf(ReleaseSource.BLURAY, listOf(Resolution.P1080, null, Resolution.P720, Resolution.P2160), QualityModifier.DISC),
    23 to qualitiesOf(ReleaseSource.DVD, SD, QualityModifier.DISC) + qualitiesOf(ReleaseSource.DVD, SD, QualityModifier.REMUX),
    24 to qualitiesOf(ReleaseSource.WORKPRINT, ANY_RESOLUTION),
    25 to qualitiesOf(ReleaseSource.CAM, ANY_RESOLUTION),
    26 to qualitiesOf(ReleaseSource.TELESYNC, ANY_RESOLUTION),
    27 to qualitiesOf(ReleaseSource.TELECINE, ANY_RESOLUTION),
    28 to qualitiesOf(ReleaseSource.SCREENER, ANY_RESOLUTION),
    29 to qualitiesOf(ReleaseSource.REGIONAL, ANY_RESOLUTION),
    30 to qualitiesOf(ReleaseSource.BLURAY, listOf(Resolution.P1080), QualityModifier.REMUX),
    31 to qualitiesOf(ReleaseSource.BLURAY, listOf(Resolution.P2160), QualityModifier.REMUX),
)
