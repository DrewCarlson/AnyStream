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
package anystream.acquisition.policy

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

private const val BYTES_PER_GB = 1_000_000_000

/** A release that doesn't exist, to show what a policy does. */
internal class ExampleRelease(
    val name: String,
    sizeInGb: Double,
) {
    val sizeBytes: Long = (sizeInGb * BYTES_PER_GB).toLong()
}

/** What sites could have for a title. Everything in it is made up. */
internal class ExampleTitle(
    /** An ISO 639-2/T code. */
    val language: String,
    val runtime: Duration,
    val isShow: Boolean,
    val releases: List<ExampleRelease>,
    /** Whose releases the season has until now. */
    val followedGroup: String? = null,
)

private const val FRENCH = "fra"
private const val ENGLISH = "eng"

/** For people who hear French, nothing would be dubbed otherwise. */
internal fun findExample(
    isForShows: Boolean,
    serverLanguage: String,
): ExampleTitle {
    val language = if (serverLanguage == FRENCH) ENGLISH else FRENCH
    return if (isForShows) createShow(language) else createMovie(language)
}

private fun createShow(language: String) =
    ExampleTitle(
        language = language,
        runtime = 45.minutes,
        isShow = true,
        followedGroup = "FOX",
        releases = listOf(
            ExampleRelease("Winter.Bakery.S02E05.1080p.WEB-DL.DUAL.DDP5.1.H.264-FOX", 1.9),
            ExampleRelease("Winter.Bakery.S02E05.MULTi.1080p.WEB-DL.DDP5.1.Atmos.HEVC-LYNX", 1.6),
            ExampleRelease("Winter.Bakery.S02E05.1080p.WEB.AV1.AAC5.1-OWL", 0.9),
            ExampleRelease("Winter.Bakery.S02E05.720p.WEB-DL.DUAL.DDP5.1.H.264-FOX", 0.8),
            ExampleRelease("Winter.Bakery.S02E05.2160p.WEB-DL.DDP5.1.HEVC-HERON", 5.2),
            ExampleRelease("Winter.Bakery.S02E05.2160p.WEB-DL.DUAL.DDP5.1.HEVC-OTTER", 5.6),
        ),
    )

private fun createMovie(language: String) =
    ExampleTitle(
        language = language,
        runtime = 115.minutes,
        isShow = false,
        releases = listOf(
            ExampleRelease("Copper.Weather.2024.1080p.BluRay.DUAL.DDP5.1.HEVC-LYNX", 5.4),
            ExampleRelease("Copper.Weather.2024.1080p.WEB-DL.DDP5.1.H.264-FOX", 6.1),
            ExampleRelease("Copper.Weather.2024.1080p.WEB.AV1.DUAL.AAC5.1-OWL", 2.8),
            ExampleRelease("Copper.Weather.2024.1080p.BluRay.REMUX.DUAL.TrueHD.7.1.Atmos.H.264-BADGER", 29.0),
            ExampleRelease("Copper.Weather.2024.2160p.WEB-DL.DUAL.DDP5.1.Atmos.DV.HDR10.HEVC-HERON", 18.3),
            ExampleRelease("Copper.Weather.2024.720p.WEB-DL.DUAL.AAC2.0.H.264-OTTER", 2.2),
        ),
    )

/** Japanese for everybody, as that is what the question about it is for. */
internal val ANIME_EXAMPLE = ExampleTitle(
    language = "jpn",
    runtime = 24.minutes,
    isShow = true,
    followedGroup = "HERON",
    releases = listOf(
        ExampleRelease("Paper.Lantern.Express.S01E08.1080p.WEB-DL.DUAL.AAC2.0.H.264-HERON", 1.4),
        ExampleRelease("Paper.Lantern.Express.S01E08.1080p.WEB-DL.JAPANESE.AAC2.0.HEVC-OWL", 0.6),
        ExampleRelease("Paper.Lantern.Express.S01E08.1080p.WEB.AV1.DUAL.Opus2.0-LYNX", 0.5),
        ExampleRelease("Paper.Lantern.Express.S01E08.720p.WEB-DL.JAPANESE.AAC2.0.H.264-OTTER", 0.7),
        ExampleRelease("Paper.Lantern.Express.S01E08.720p.WEB-DL.DUAL.AAC2.0.H.264-HERON", 0.8),
        ExampleRelease("Paper.Lantern.Express.S01E08.2160p.WEB-DL.JAPANESE.AAC2.0.HEVC-FOX", 3.1),
        ExampleRelease("Paper.Lantern.Express.S01E08.2160p.WEB-DL.DUAL.AAC2.0.HEVC-BADGER", 3.3),
    ),
)
