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
package anystream.client.util

import anystream.models.ItemChangeKind
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.ProblemCode
import anystream.models.RunCause
import anystream.models.UserId
import anystream.models.api.ItemChangeView
import anystream.models.api.ProblemGroupView
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class ActivityTextTest :
    FunSpec({
        test("last changes say what happened and why") {
            ItemChangeView(ItemChangeKind.MATCHED, 0, RunCause.WATCHER, null, null, 1, "Dune").describe() shouldBe
                "Matched to Dune · folder watcher"
            ItemChangeView(ItemChangeKind.MANUALLY_MATCHED, 0, RunCause.USER, UserId("u"), "Alex", null, "Arrival").describe() shouldBe
                "Match chosen: Arrival · by Alex"
        }

        test("every problem has wording and a fix that matches whether it blocks the file") {
            ProblemCode.entries.forEach { code ->
                code.text().title.isNotBlank() shouldBe true
                if (!code.retriable && code.blocking) (code.text().fix != ProblemFix.Retry) shouldBe true
            }
            ProblemCode.NO_MATCH.filesLabel(4) shouldBe "4 files not matched"
            ProblemCode.NO_MATCH.filesLabel(1) shouldBe "1 file not matched"
            ProblemCode.WAITING_FOR_DETAILS.filesLabel(2) shouldBe "2 files waiting for details"
        }

        test("the types of files that were left out are named, the most frequent ones first") {
            skippedFilesLabel(emptyMap()) shouldBe null
            skippedFilesLabel(mapOf("zip" to 1)) shouldBe "1 file with an unsupported type: zip"
            skippedFilesLabel(mapOf("mobi" to 4, "zip" to 14)) shouldBe "18 files with unsupported types: zip, mobi"
            skippedFilesLabel(mapOf("a" to 1, "b" to 1, "c" to 1, "d" to 1, "e" to 2, "f" to 1)) shouldBe
                "7 files with unsupported types: e, a, b, c and 2 more"
        }

        test("a retry is only announced with its time, as chosen titles aren't tried again automatically") {
            ("automatically" in ProblemCode.PROVIDER_UNAVAILABLE.text().explanation) shouldBe false
        }

        test("folders say which seasons are affected and what to do") {
            seasonsLabel(emptyList()) shouldBe null
            seasonsLabel(listOf(2)) shouldBe "Season 2"
            seasonsLabel(listOf(0)) shouldBe "Specials"
            seasonsLabel(listOf(5, 1, 2, 3, 0)) shouldBe "Seasons 1–3, 5 · Specials"

            fun group(
                kind: MediaKind,
                vararg problems: Pair<ProblemCode, Int>,
            ) = ProblemGroupView("Dark", LibraryId("library"), "Library", kind, files = 9, problems = mapOf(*problems))
            group(MediaKind.TV, ProblemCode.UNCERTAIN_MATCH to 1, ProblemCode.NO_MATCH to 8).nextStep() shouldBe "Choose the show"
            group(MediaKind.MOVIE, ProblemCode.UNCERTAIN_MATCH to 9).nextStep() shouldBe "Keep the matches or choose another title"
            group(MediaKind.TV, ProblemCode.PROVIDER_UNAVAILABLE to 9).nextStep() shouldBe "Try again"
        }
    })
