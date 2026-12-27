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
import anystream.acquisition.release.ReleaseSource

/** Like `1080p WEB-DL`, the same in all languages. Null when nothing is known. */
internal fun Quality.toText(): String? =
    listOfNotNull(
        resolution?.let { "${it.height}p" },
        source?.toText(),
        when (modifier) {
            QualityModifier.NONE -> null
            QualityModifier.REMUX -> "Remux"
            QualityModifier.DISC -> "Disc"
            QualityModifier.RAW -> "Raw"
        },
    ).joinToString(" ").ifEmpty { null }

internal fun ReleaseSource.toText(): String =
    when (this) {
        ReleaseSource.WORKPRINT -> "Workprint"
        ReleaseSource.CAM -> "CAM"
        ReleaseSource.TELESYNC -> "Telesync"
        ReleaseSource.TELECINE -> "Telecine"
        ReleaseSource.SCREENER -> "Screener"
        ReleaseSource.REGIONAL -> "Regional"
        ReleaseSource.TV -> "TV"
        ReleaseSource.DVD -> "DVD"
        ReleaseSource.WEB_RIP -> "WEBRip"
        ReleaseSource.WEB_DL -> "WEB-DL"
        ReleaseSource.BLURAY -> "Blu-ray"
    }
