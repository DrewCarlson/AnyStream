/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
package anystream.media.file

import anystream.media.file.ParsedFileNameResult.Tv.EpisodeFile
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeTypeOf
import kotlinx.datetime.LocalDate
import kotlin.io.path.Path

class TvFileNameParserTest :
    FunSpec({
        lateinit var fileNameParser: TvFileNameParser
        beforeEach {
            fileNameParser = TvFileNameParser()
        }

        test("parse season folder with number") {
            val fileName = Path("1")
            val result = fileNameParser
                .parseFileName(fileName)
                .shouldBeTypeOf<ParsedFileNameResult.Tv.SeasonFolder>()

            result.seasonNumber shouldBe 1
        }

        test("parse season folder with padded number") {
            val fileName = Path("01")
            val result = fileNameParser
                .parseFileName(fileName)
                .shouldBeTypeOf<ParsedFileNameResult.Tv.SeasonFolder>()

            result.seasonNumber shouldBe 1
        }

        test("parse season folder with Season and number") {
            val fileName = Path("Season 1")
            val result = fileNameParser
                .parseFileName(fileName)
                .shouldBeTypeOf<ParsedFileNameResult.Tv.SeasonFolder>()

            result.seasonNumber shouldBe 1
        }

        test("parse season folder with Season and padded number") {
            val fileName = Path("Season 01")
            val result = fileNameParser
                .parseFileName(fileName)
                .shouldBeTypeOf<ParsedFileNameResult.Tv.SeasonFolder>()

            result.seasonNumber shouldBe 1
        }

        test("parse simple episode file") {
            val fileName = Path("Friends.S1E1.mkv")
            val result = fileNameParser
                .parseFileName(fileName)
                .shouldBeTypeOf<ParsedFileNameResult.Tv.EpisodeFile>()

            result.seasonNumber shouldBe 1
            result.episodeNumber shouldBe 1
        }

        test("parse simple episode file with padded numbers") {
            val fileName = Path("Friends.S01E01.mkv")
            val result = fileNameParser
                .parseFileName(fileName)
                .shouldBeTypeOf<ParsedFileNameResult.Tv.EpisodeFile>()

            result.seasonNumber shouldBe 1
            result.episodeNumber shouldBe 1
        }

        test("should parse show folder") {
            val fileName = Path("Friends (1994)")
            val result = fileNameParser
                .parseFileName(fileName)
                .shouldBeTypeOf<ParsedFileNameResult.Tv.ShowFolder>()

            result.name shouldBe "Friends"
            result.year shouldBe 1994
        }

        test("release names of show folders") {
            mapOf(
                "The.Office.US.S01-S09.1080p.BluRay" to ("The Office US" to null),
                "The.Crown.2016.S01-S06.1080p" to ("The Crown" to 2016),
                "The Wire S01 1080p" to ("The Wire" to null),
            ).forEach { (folder, expected) ->
                val result = fileNameParser.parseFileName(Path(folder)).shouldBeTypeOf<ParsedFileNameResult.Tv.ShowFolder>()
                (result.name to result.year) shouldBe expected
            }
        }

        test("folders of seasons and specials") {
            mapOf(
                "S01" to 1,
                "Season 00" to 0,
                "Specials" to 0,
                "Staffel 2" to 2,
                "2nd Season" to 2,
            ).forEach { (folder, season) ->
                fileNameParser.parseFileName(Path(folder)) shouldBe ParsedFileNameResult.Tv.SeasonFolder(season)
            }
        }

        fun numbered(
            season: Int,
            episode: Int,
            last: Int? = null,
        ) = EpisodeFile(season, episode, last)

        fun absolute(
            number: Int,
            last: Int? = null,
        ) = EpisodeFile(absoluteNumber = number, lastEpisodeNumber = last)

        fun aired(date: String) = EpisodeFile(airDate = LocalDate.parse(date))

        test("names of episodes") {
            val names = mapOf(
                // Seasons and episodes.
                "Friends.S01E02.1080p.BluRay.x264" to numbered(1, 2),
                "Friends - s1e2 - The One" to numbered(1, 2),
                "Friends_S01E02_720p" to numbered(1, 2),
                "Friends S01 E02" to numbered(1, 2),
                "friends.s01.e02.web" to numbered(1, 2),
                "Friends S01E02v2" to numbered(1, 2),
                "Friends - Season 1 Episode 2" to numbered(1, 2),
                "Friends Staffel 1 Folge 2" to numbered(1, 2),
                "Friends 1x02 Pilot" to numbered(1, 2),
                "Friends [1x02]" to numbered(1, 2),
                "Pokemon.S01E1071" to numbered(1, 1071),
                "Friends S00E05" to numbered(0, 5),
                "Friends.1994.S01E02" to numbered(1, 2),
                "Show.S01E05.DDP5.1.x264" to numbered(1, 5),
                "[Group] Show S2 - 05 (1080p) [ABCD1234]" to numbered(2, 5),
                "[Group] Show 2nd Season - 05 [1080p]" to numbered(2, 5),
                "Show Season 2 - 05 - Title" to numbered(2, 5),
                "Show.S2024E05" to numbered(2024, 5),
                // Several episodes.
                "Friends.S01E01E02.720p" to numbered(1, 1, 2),
                "Friends.S01E01E02E03" to numbered(1, 1, 3),
                "Friends.S01E01-E02.720p" to numbered(1, 1, 2),
                "Friends - S01E01-S01E02" to numbered(1, 1, 2),
                "Friends.S01E01-02" to numbered(1, 1, 2),
                "Friends.S01E01.E02" to numbered(1, 1, 2),
                "Friends S01E01 & E02" to numbered(1, 1, 2),
                // The second one isn't in the file.
                "Friends.S01E01E03" to numbered(1, 1),
                "Friends.S01E01.S01E03" to numbered(1, 1),
                "Friends.S01E01-E03" to numbered(1, 1, 3),
                "Friends 1x01-02" to numbered(1, 1, 2),
                "Friends.S01E05-06-07" to numbered(1, 5, 7),
                "Friends - S01E05-06-07-08 - Title" to numbered(1, 5, 8),
                "Friends 1x01-02-03" to numbered(1, 1, 3),
                "Friends.S01E05-06-2019" to numbered(1, 5, 6),
                "Friends.S01E05-06-1080p" to numbered(1, 5, 6),
                "Friends.S01E05-07-06" to numbered(1, 5, 7),
                "Friends.S01E05-1080-06" to numbered(1, 5),
                "Friends 1x01-1x02" to numbered(1, 1, 2),
                "Friends.1x01x02" to numbered(1, 1, 2),
                "[Group] Show - 01-02 [1080p]" to absolute(1, 2),
                // No ranges.
                "Friends.S01E01-1080p" to numbered(1, 1),
                "Friends.S01E01-720p" to numbered(1, 1),
                "Friends.S01E01-10bit" to numbered(1, 1),
                "Friends.S01E05-E02" to numbered(1, 5),
                "Friends.S01E01-E24" to numbered(1, 1),
                "Friends.S01E10-S02E11" to numbered(1, 10),
                "Friends.S01E01-2" to numbered(1, 1),
                "Friends 1x01-1080p" to numbered(1, 1),
                // Dates.
                "The.Daily.Show.2024.03.15.Guest.1080p.WEB" to aired("2024-03-15"),
                "The Daily Show - 2024-03-15 - Guest" to aired("2024-03-15"),
                "The Daily Show 2024 03 15" to aired("2024-03-15"),
                "The.Daily.Show.S29E15.2024.03.15" to numbered(29, 15),
                "2024-03-15" to aired("2024-03-15"),
                // Numbers of all episodes.
                "[SubsPlease] One Piece - 1071 (1080p) [A1B2C3D4]" to absolute(1071),
                "[Group] Show - 05v2 [720p]" to absolute(5),
                "[Group]_Show_-_05_[1080p][Hi10P]" to absolute(5),
                "[Group][Show][05][1080p][HEVC-10bit]" to absolute(5),
                "[Group] 86 - 05 [1080p]" to absolute(5),
                "[Group] Mob Psycho 100 - 05 [1080p]" to absolute(5),
                "[Group] Show 2019 - 05" to absolute(5),
                "Show - 05 - The Title" to absolute(5),
                "Show - 03 - 24 Hours" to absolute(3),
                "Show E05" to absolute(5),
                "Show.E05.1080p.WEB.H264" to absolute(5),
                "Show Ep. 5" to absolute(5),
                "Show Episode 12 [720p]" to absolute(12),
                "Naruto 135" to absolute(135),
                "Naruto.135.720p.x264" to absolute(135),
                "Show - 12 1080p AAC2.0 H.264" to absolute(12),
                "05 - The Title" to absolute(5),
                "05. The Title" to absolute(5),
                "5" to absolute(5),
                "01" to absolute(1),
            )
            assertSoftly {
                names.forEach { (name, expected) ->
                    withClue(name) { fileNameParser.parseFileName(Path("$name.mkv")) shouldBe expected }
                }
            }
        }

        test("names without an episode") {
            assertSoftly {
                listOf(
                    "Friends 1994",
                    "Friends (1994)",
                    "Friends.1994.1080p.BluRay.x264",
                    "Friends 1080p",
                    "Friends DDP5.1x264",
                    "Friends 1920x1080",
                    "[Group] Show [ABCD1234]",
                    "[Group] Show [12345678]",
                    "Friends.2024.13.45.Guest",
                    "Show - 12.5 [1080p]",
                    "Show NCOP1",
                    "Show NCED 02 [1080p]",
                    "Show OVA 02",
                    "Show - OVA - 02",
                    "Show Movie 03",
                    "Friends Season 2",
                    "Friends S02",
                    "Friends S01-S03",
                    "Friends Part 02",
                    "Friends",
                ).forEach { name ->
                    withClue(name) { fileNameParser.parseFileName(Path("$name.mkv")).shouldBeTypeOf<ParsedFileNameResult.Tv.ShowFolder>() }
                }
            }
        }
    })
