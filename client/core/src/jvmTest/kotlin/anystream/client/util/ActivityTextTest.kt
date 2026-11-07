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
import anystream.models.ProblemCode
import anystream.models.RunCause
import anystream.models.UserId
import anystream.models.api.ItemChangeView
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
        }
    })
