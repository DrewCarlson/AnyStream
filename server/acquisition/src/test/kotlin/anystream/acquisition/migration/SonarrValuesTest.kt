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
import anystream.acquisition.release.ReleaseParser
import anystream.acquisition.release.ReleaseSource
import anystream.acquisition.release.Resolution
import anystream.models.ColonStyle
import anystream.models.EpisodeStyle
import anystream.models.api.FileNamePatternField
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe

/** What a release of each quality of Sonarr says about itself. */
private val RELEASES = mapOf(
    1 to "480p.HDTV.x264",
    2 to "DVDRip.x264",
    3 to "1080p.WEB-DL.x264",
    4 to "720p.HDTV.x264",
    5 to "720p.WEB-DL.x264",
    6 to "720p.BluRay.x264",
    7 to "1080p.BluRay.x264",
    8 to "480p.WEB-DL.x264",
    9 to "1080p.HDTV.x264",
    10 to "1080i.HDTV.MPEG2",
    12 to "480p.WEBRip.x264",
    13 to "480p.BluRay.x264",
    14 to "720p.WEBRip.x264",
    15 to "1080p.WEBRip.x264",
    16 to "2160p.HDTV.x265",
    17 to "2160p.WEBRip.x265",
    18 to "2160p.WEB-DL.x265",
    19 to "2160p.BluRay.x265",
    20 to "1080p.BluRay.REMUX.AVC",
    21 to "2160p.BluRay.REMUX.HEVC",
    22 to "576p.BluRay.x264",
)

private val LANGUAGES =
    "eng fra spa deu ita dan nld jpn isl zho rus pol vie swe nor fin tur por nld ell kor hun heb lit ces ara hin bul mal ukr slk tha por " +
        "spa ron lav fas cat hrv srp bos est tam ind mkd slv aze uzb msa urd roh kat gle"

private fun names(
    file: String = "{Series Title} - S{season:00}E{episode:00} - {Episode Title} {Quality Full}",
    seasonFolder: String = "Season {season}",
    episodeStyle: Int = 5,
    colon: Int = 4,
) = SonarrNames(
    renameEpisodes = true,
    standardEpisodeFormat = file,
    dailyEpisodeFormat = "{Series Title} - {Air-Date} - {Episode Title} {Quality Full}",
    animeEpisodeFormat = "{Series Title} - S{season:00}E{episode:00} - {Episode Title} {Quality Full}",
    seriesFolderFormat = "{Series Title}",
    seasonFolderFormat = seasonFolder,
    specialsFolderFormat = "Specials",
    multiEpisodeStyle = episodeStyle,
    colonReplacementFormat = colon,
)

class SonarrValuesTest :
    FunSpec({
        test("each quality accepts its releases") {
            sonarrQualities.keys shouldBe RELEASES.keys
            val parser = ReleaseParser()
            for ((id, name) in RELEASES) {
                withClue("$id: $name") {
                    sonarrQualities.getValue(id) shouldContain
                        parser.parse("Quiet.River.S01E02.$name-GROUP").shouldNotBeNull().quality
                }
            }
            val all = sonarrQualities.values.flatten()
            all.distinct().size shouldBe all.size
            ArrValues.SONARR.findQuality(0).shouldBeNull()
        }

        test("the same number is another quality than in Radarr") {
            val remux = Quality(Resolution.P1080, ReleaseSource.BLURAY, QualityModifier.REMUX)
            ArrValues.SONARR.findQuality(20) shouldBe remux
            ArrValues.RADARR.findQuality(20) shouldBe Quality(Resolution.P480, ReleaseSource.BLURAY)
            for ((sonarr, radarr) in listOf(13 to 20, 20 to 30, 21 to 31, 22 to 21)) {
                ArrValues.SONARR.findQuality(sonarr) shouldBe ArrValues.RADARR.findQuality(radarr)
            }
            ArrValues.RADARR.findQuality(13).shouldBeNull()
        }

        test("equal profiles of both programs are the same, although Sonarr has no language in them") {
            fun profile(
                quality: Int,
                language: ArrLanguage?,
            ) = ArrProfile(1, "HD", true, quality, listOf(ArrProfileItem(quality = ArrQuality(quality), allowed = true)), language)

            profile(20, null).convert(30, ArrValues.SONARR).profile shouldBe
                profile(30, ArrLanguage(-2)).convert(30, ArrValues.RADARR).profile
        }

        test("languages have their own numbers") {
            val expected = LANGUAGES.split(' ')
            sonarrLanguages.keys shouldBe (1..53).toSet()
            sonarrLanguages.toSortedMap().values.toList() shouldContainExactly expected
            ArrValues.SONARR.findLanguage(26) shouldBe "ara"
            ArrValues.RADARR.findLanguage(26) shouldBe "hin"
            for (id in listOf(-2, 0, 54)) ArrValues.SONARR.findLanguage(id).shouldBeNull()
        }

        test("names are taken over with their styles") {
            names().toPatterns().run {
                titleFolder shouldBe "{Series Title}"
                seasonFolder shouldBe "Season {season}"
                specialsFolder shouldBe "Specials"
                dailyFile shouldBe "{Series Title} - {Air-Date} - {Episode Title} {Quality Full}"
            }
            (0..5).map { names(episodeStyle = it).toPatterns().episodeStyle } shouldContainExactly listOf(
                EpisodeStyle.EXTEND,
                EpisodeStyle.DUPLICATE,
                EpisodeStyle.REPEAT,
                EpisodeStyle.SCENE,
                EpisodeStyle.RANGE,
                EpisodeStyle.PREFIXED_RANGE,
            )
            (0..5).map { names(colon = it).toPatterns().colonStyle } shouldContainExactly listOf(
                ColonStyle.DELETE,
                ColonStyle.DASH,
                ColonStyle.SPACE_DASH,
                ColonStyle.SPACE_DASH_SPACE,
                ColonStyle.SMART,
                ColonStyle.SMART,
            )
            names(colon = 4).hasCustomColon shouldBe false
            names(colon = 5).hasCustomColon shouldBe true
        }

        test("a pattern that can't be used is named") {
            names().toPatterns().findUnusableForShows().shouldBeEmpty()
            names(file = "{Series Title} {TvMazeId} - S{season:00}E{episode:00}").toPatterns().findUnusableForShows() shouldContainExactly
                listOf(FileNamePatternField.FILE)
        }
    })
