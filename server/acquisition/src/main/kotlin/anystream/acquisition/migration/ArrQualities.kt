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
import kotlinx.serialization.Serializable

/** The only thing that tells them apart for sure is the [id], names can be changed. It means something else in each program. */
@Serializable
class ArrQuality(
    val id: Int,
    @Serializable(CleanText::class)
    val name: String = "",
)

internal val SD = listOf(Resolution.P480, null, Resolution.P576)

internal fun qualitiesOf(
    source: ReleaseSource,
    resolution: Resolution,
): Set<Quality> = qualitiesOf(source, listOf(resolution))

internal fun qualitiesOf(
    source: ReleaseSource,
    resolutions: List<Resolution?>,
    modifier: QualityModifier = QualityModifier.NONE,
): Set<Quality> = resolutions.mapTo(linkedSetOf()) { Quality(it, source, modifier) }
