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
import anystream.acquisition.release.ReleaseParser
import anystream.acquisition.release.ReleaseSource
import anystream.acquisition.release.Resolution
import anystream.models.ReleaseOrigin
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

private const val WEB_1080 = 3
private const val BLURAY_1080 = 7
private const val HDTV_1080 = 9
private const val REMUX_1080 = 20
private const val DVD = 2

private val confirmed = ArrValues(
    ReleaseOrigin.SONARR,
    sonarrQualities,
    sonarrLanguages,
    guessedSources = setOf(ReleaseSource.TV, ReleaseSource.DVD),
    checksOwnNames = true,
)

class SonarrFilesTest :
    FunSpec({
        fun read(
            fileName: String,
            quality: Int?,
            values: ArrValues = ArrValues.SONARR,
            sceneName: String? = null,
            downloadNames: List<String> = emptyList(),
            originalNames: List<String> = emptyList(),
            titles: List<String> = emptyList(),
        ): ImportedRelease =
            ArrFileInfo(
                sceneName = sceneName,
                downloadNames = downloadNames,
                originalNames = originalNames,
                fileName = fileName,
                quality = quality?.let { ArrFileQuality(ArrQuality(it)) },
                edition = null,
                releaseGroup = null,
                titles = titles,
            ).readRelease(ReleaseParser(), values)

        val unknown = Quality(Resolution.P1080)

        test("the name of the release states the source") {
            read("Show - S01E02.mkv", WEB_1080, sceneName = "Show.S01E02.1080p.WEB-DL.x264-GROUP").run {
                title shouldBe "Show.S01E02.1080p.WEB-DL.x264-GROUP"
                release.quality shouldBe Quality(Resolution.P1080, ReleaseSource.WEB_DL)
            }
            read("Show - S01E02.mkv", HDTV_1080, originalNames = listOf("Show.S01E02.1080p.WEB-DL.x264-GROUP.mkv")).run {
                title.shouldBeNull()
                release.quality shouldBe Quality(Resolution.P1080, ReleaseSource.WEB_DL)
            }
        }

        test("without a name that states it, no source is trusted") {
            for (quality in listOf(WEB_1080, BLURAY_1080, REMUX_1080, HDTV_1080)) {
                withClue("$quality") { read("Show - S01E02.mkv", quality).release.quality shouldBe unknown }
            }
        }

        test("only sources that Sonarr never guesses can be trusted later") {
            val name = "Show - S01E02.mkv"
            read(name, WEB_1080, confirmed).release.quality shouldBe Quality(Resolution.P1080, ReleaseSource.WEB_DL)
            read(name, REMUX_1080, confirmed).release.quality shouldBe sonarrQualities.getValue(REMUX_1080).first()
            read(name, HDTV_1080, confirmed).release.quality shouldBe unknown
            read(name, DVD, confirmed)
                .release.quality.source
                .shouldBeNull()
            read(name, BLURAY_1080, confirmed).release.quality shouldBe Quality(Resolution.P1080, ReleaseSource.BLURAY)
            read("Show - S01E02.m2ts", BLURAY_1080, confirmed).release.quality shouldBe unknown
            read(name, WEB_1080, confirmed, titles = listOf("Show", "A Tangled Web")).release.quality shouldBe unknown
        }

        test("a guess that Sonarr has written into a name isn't known") {
            read("Show - S01E02 - Pilot HDTV-1080p.mkv", HDTV_1080).release.quality shouldBe unknown
            read("Show - S01E02.mkv", HDTV_1080, originalNames = listOf("Show - S01E02 HDTV-1080p.mkv")).release.quality shouldBe unknown
            read("Show - S01E02 Bluray-1080p.m2ts", BLURAY_1080).release.quality shouldBe unknown
            // The present name only counts when there is no other one.
            read("Show - S01E02 WEBDL-1080p.mkv", WEB_1080, downloadNames = listOf("Show S01E02")).release.quality shouldBe unknown
            read("Show - S01E02 WEBDL-1080p.mkv", WEB_1080).release.quality shouldBe Quality(Resolution.P1080, ReleaseSource.WEB_DL)
            read("Show - S01E02 HDTV-1080p.mkv", null)
                .release.quality.source
                .shouldBeNull()
        }

        test("a word in a title is no source") {
            val titles = listOf("Show", "A Tangled Web")
            read("Show - S01E02 - A Tangled Web.mkv", WEB_1080, titles = titles).release.quality shouldBe unknown
            read("Show - S01E02 - A Tangled Web Bluray-1080p.mkv", BLURAY_1080, titles = titles).release.quality shouldBe
                Quality(Resolution.P1080, ReleaseSource.BLURAY)
        }
    })
