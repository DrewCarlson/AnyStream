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
package anystream.acquisition.importing

import anystream.acquisition.release.Quality
import anystream.acquisition.release.ReleaseName
import anystream.acquisition.release.ReleaseSource
import anystream.acquisition.release.Resolution
import anystream.media.file.ParsedFileNameResult
import anystream.media.file.TvFileNameParser
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.ReleaseNumbering
import anystream.models.api.FILE_NAME_PATTERN_LENGTH_MAX
import anystream.models.api.FileNameIssueKind
import anystream.models.api.FileNamePatternField
import anystream.models.api.FileNamePatterns
import anystream.models.api.FileNamePreset
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import kotlinx.datetime.LocalDate
import kotlin.io.path.Path

class ImportNamesTest :
    FunSpec({
        val movie = ImportTitle(MetadataId("movie"), MediaKind.MOVIE, "Mission: Harbor", year = 1996)
        val show = ImportTitle(MetadataId("show"), MediaKind.TV, "Dark Harbor", year = 2020)

        fun episode(
            number: Int,
            season: Int = 1,
        ) = ImportEpisode(MetadataId("s${season}e$number"), season, number, absolute = number, LocalDate(2020, 1, number), "Title $number")

        fun presetOf(
            preset: FileNamePreset,
            kind: MediaKind,
        ) = fileNamePresets.single { it.preset == preset && it.mediaKind == kind }.patterns

        test("the simple names have neither a quality nor a character that some systems refuse") {
            val names = ImportNames.read(presetOf(FileNamePreset.SIMPLE, MediaKind.MOVIE), MediaKind.MOVIE)
            names.nameTitleFolder(movie.toValues()) shouldBe "Mission - Harbor (1996)"
            val release = ReleaseName("name", quality = Quality(Resolution.P1080, ReleaseSource.WEB_DL))
            names.nameFile(movie.toValues(release = release)) shouldBe "Mission - Harbor (1996)"
        }

        test("episodes are in the folder of their season") {
            val names = ImportNames.read(presetOf(FileNamePreset.SIMPLE, MediaKind.TV), MediaKind.TV)
            val values = show.toValues(listOf(episode(1), episode(2)))
            names.nameTitleFolder(values) shouldBe "Dark Harbor"
            names.nameSeasonFolder(values) shouldBe "Season 01"
            names.nameFile(values) shouldStartWith "Dark Harbor - S01E01-E02 - "
            val special = show.toValues(listOf(episode(4, season = 0)))
            names.nameSeasonFolder(special) shouldBe "Specials"
            names.nameFile(special) shouldBe "Dark Harbor - S00E04 - Title 4"
            val folder = TvFileNameParser().parseFileName(Path("Specials"))
            (folder as ParsedFileNameResult.Tv.SeasonFolder).seasonNumber shouldBe 0
        }

        test("a file with the end of a season and the next start is named by the season of its first episode") {
            val names = ImportNames.read(presetOf(FileNamePreset.SIMPLE, MediaKind.TV), MediaKind.TV)
            names.nameFile(show.toValues(listOf(episode(3), episode(1, season = 2)))) shouldBe "Dark Harbor - S01E03 - Title 3"
        }

        test("shows with other numbers use their own pattern, or the usual one") {
            val patterns = presetOf(FileNamePreset.WITH_QUALITY, MediaKind.TV)
            val values = show.toValues(listOf(episode(1)))
            ImportNames.read(patterns, MediaKind.TV).nameFile(values, ReleaseNumbering.DAILY) shouldStartWith
                "Dark Harbor (2020) - 2020-01-01 - Title 1"
            val simple = ImportNames.read(presetOf(FileNamePreset.SIMPLE, MediaKind.TV), MediaKind.TV)
            simple.nameFile(values, ReleaseNumbering.DAILY) shouldBe "Dark Harbor - S01E01 - Title 1"
        }

        test("a long title leaves space for the language of subtitles") {
            val names = ImportNames.read(presetOf(FileNamePreset.SIMPLE, MediaKind.TV), MediaKind.TV)
            val long = show.toValues(listOf(episode(1).let { ImportEpisode(it.id, 1, 1, title = "long ".repeat(100)) }))
            val name = names.nameFile(long)
            name shouldStartWith "Dark Harbor - S01E01 - long"
            ("$name.pt-BR.forced.srt".encodeToByteArray().size <= 255) shouldBe true
        }

        context("the check of patterns") {
            for (info in fileNamePresets) {
                test("accepts ${info.preset} for ${info.mediaKind}") {
                    val preview = previewFileNames(info.patterns, info.mediaKind)
                    preview.issues.shouldBeEmpty()
                    preview.examples.all { it.isReadable } shouldBe true
                }
            }

            fun check(patterns: FileNamePatterns) = previewFileNames(patterns, MediaKind.TV).issues.map { it.field to it.kind }

            val simple = presetOf(FileNamePreset.SIMPLE, MediaKind.TV)

            test("shows files below their folders") {
                val preview = previewFileNames(simple, MediaKind.TV)
                preview.examples.map { it.path } shouldContain "Twin Peaks/Season 01/Twin Peaks - S01E01 - Pilot.mkv"
                preview.examples.single { it.field == FileNamePatternField.SPECIALS_FOLDER }.path shouldBe "Twin Peaks/Specials"
            }

            test("tells what is wrong and where") {
                check(FileNamePatterns("{Series Title}", "{Series Title} - {Episode Title}")) shouldContain
                    (FileNamePatternField.FILE to FileNameIssueKind.MISSING_EPISODE)
                check(FileNamePatterns("{Series Title}", simple.file, seasonFolder = "Season")) shouldContain
                    (FileNamePatternField.SEASON_FOLDER to FileNameIssueKind.MISSING_SEASON)
                check(FileNamePatterns("{Series Title}", simple.file, specialsFolder = "Specials")).shouldBeEmpty()
                check(FileNamePatterns("{Series Title", simple.file)) shouldContain
                    (FileNamePatternField.TITLE_FOLDER to FileNameIssueKind.UNCLOSED_BRACE)
                check(FileNamePatterns("{Series Title}", simple.file + "x".repeat(FILE_NAME_PATTERN_LENGTH_MAX))) shouldContain
                    (FileNamePatternField.FILE to FileNameIssueKind.TOO_LONG)
            }

            test("shows the name that can't be read first") {
                // Without a quality behind it, the year could belong to the title.
                val patterns = FileNamePatterns("{Movie Title} ({Release Year})", "{Movie Title} {Release Year} {Quality Resolution}")
                val preview = previewFileNames(patterns, MediaKind.MOVIE)
                preview.issues.map { it.field to it.kind } shouldBe
                    listOf(FileNamePatternField.FILE to FileNameIssueKind.NOT_READABLE)
                preview.examples.filter { it.field == FileNamePatternField.FILE }.map { it.path to it.isReadable } shouldBe
                    listOf("Alien (1979)/Alien 1979.mkv" to false, "Alien (1979)/Alien 1979 1080p.mkv" to true)
            }

            test("refuses names that a scan would read as something else") {
                check(FileNamePatterns("{Series Title}", simple.file, specialsFolder = "Bonus")) shouldContain
                    (FileNamePatternField.SPECIALS_FOLDER to FileNameIssueKind.NOT_READABLE)
            }
        }
    })
