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
package anystream.metadata.core

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

class EpisodeTitlesTest :
    FunSpec({
        listOf(
            "Luffy's Past" to "Luffys Past",
            "The Trial, Part 1" to "The Trial (1)",
            "The Trial, Part 1" to "The Trial Pt. I",
            "The Trial (1 of 2)" to "The Trial, Part One",
            "Café & Bar" to "Cafe and Bar",
            "Hōgyoku" to "Hogyoku",
            "Barrier-Barrier!" to "Barrier Barrier",
        ).forEach { (title, other) ->
            test("$title is the same as $other") {
                episodeTitleKey(title) shouldBe episodeTitleKey(other)
            }
        }

        test("the parts of an episode are different") {
            (episodeTitleKey("The Trial (1)") == episodeTitleKey("The Trial (2)")) shouldBe false
            (episodeTitleKey("The Trial") == episodeTitleKey("The Trial (2)")) shouldBe false
        }

        listOf(
            null,
            "",
            " ",
            "Episode 12",
            "Folge 3",
            "Chapter One",
            "TBA",
            "TBD",
            "Untitled",
            "Part 2",
            "12",
            "第12話",
            "!",
        ).forEach { title ->
            test("no episode is known by the title '$title'") { episodeTitleKey(title).shouldBeNull() }
        }

        test("a title can be the one of several episodes") {
            episodeTitleKeys("The Trial (1-2)") shouldBe listOf(listOf("The Trial (1)", "The Trial (2)").map(::episodeTitleKey))
            episodeTitleKeys("The Trial Parts 1 & 2").first() shouldBe listOf("thetrial1", "thetrial2")
            episodeTitleKeys("The Trial + The Verdict") shouldBe listOf(listOf("thetrial", "theverdict"))
            episodeTitleKeys("The Trial") shouldBe emptyList()
            episodeTitleKeys("Lost & Found (1) / Lost & Found (2)").first() shouldBe listOf("lostfound1", "lostfound2")
        }
    })
