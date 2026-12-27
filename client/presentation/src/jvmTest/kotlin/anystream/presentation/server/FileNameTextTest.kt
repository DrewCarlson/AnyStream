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
package anystream.presentation.server

import anystream.models.ColonStyle
import anystream.models.EpisodeStyle
import anystream.models.MediaKind
import anystream.models.api.FileNameIssue
import anystream.models.api.FileNameIssueKind
import anystream.models.api.FileNamePatternField
import anystream.models.api.FileNamePatterns
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

class FileNameTextTest :
    FunSpec({
        val patterns = FileNamePatterns(
            titleFolder = "{Series Title}",
            file = "S{season:00}E{episode:00}",
            seasonFolder = "Season {season:00}",
            colonStyle = ColonStyle.DASH,
            episodeStyle = EpisodeStyle.SCENE,
        )

        test("changing a field keeps all others") {
            val changed = patterns.with(FileNamePatternField.DAILY_FILE, "{Air-Date}")
            changed.dailyFile shouldBe "{Air-Date}"
            changed.with(FileNamePatternField.DAILY_FILE, "") shouldBe patterns
            patterns.with(colonStyle = ColonStyle.DELETE).with(colonStyle = ColonStyle.DASH) shouldBe patterns
        }

        test("each field reads what was written to it") {
            FileNamePatternField.entries.forEach { patterns.with(it, "changed")[it] shouldBe "changed" }
        }

        test("an empty optional field means the usual pattern, a required one stays empty") {
            patterns.with(FileNamePatternField.SEASON_FOLDER, " ").seasonFolder.shouldBeNull()
            patterns.with(FileNamePatternField.FILE, "").file shouldBe ""
        }

        test("fields that can be empty say what is used then") {
            FileNamePatternField.entries.filter { it.default == null } shouldBe
                listOf(FileNamePatternField.TITLE_FOLDER, FileNamePatternField.FILE)
            FileNamePatternField.SEASON_FOLDER.default shouldBe "Season {season:00}"
        }

        test("movies have no fields and placeholders for episodes") {
            (mainFieldsOf(MediaKind.MOVIE) + furtherFieldsOf(MediaKind.MOVIE)) shouldNotContain FileNamePatternField.SEASON_FOLDER
            (mainFieldsOf(MediaKind.TV) + furtherFieldsOf(MediaKind.TV)).toSet() shouldBe FileNamePatternField.entries.toSet()
            fileNamePlaceholders(MediaKind.MOVIE).flatMap { it.placeholders }.none { "episode" in it.token.lowercase() } shouldBe true
        }

        test("issues name the wrong part") {
            FileNameIssue(FileNamePatternField.FILE, FileNameIssueKind.UNKNOWN_TOKEN, "{Titel}").message(MediaKind.MOVIE) shouldBe
                "The placeholder \"{Titel}\" doesn't exist."
            FileNameIssue(null, FileNameIssueKind.MISSING_TITLE_OR_YEAR).message(MediaKind.TV) shouldContain "{Series Title}"
            val missing = FileNameIssue(FileNamePatternField.FILE, FileNameIssueKind.MISSING_TITLE_OR_YEAR)
            missing.message(MediaKind.MOVIE, "{Movie CleanTitle}") shouldBe "Add {Release Year}, so the movie is recognized."
            missing.message(MediaKind.MOVIE, "{release.year}") shouldBe "Add {Movie Title}, so the movie is recognized."
            missing.message(MediaKind.MOVIE, "x") shouldBe "Add {Movie Title} and {Release Year}, so the movie is recognized."
            FileNameIssue(null, null).message(MediaKind.TV).isNotBlank() shouldBe true
        }
    })
