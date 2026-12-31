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
package anystream.presentation.books

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

class PageSpreadsTest :
    FunSpec({
        test("the cover is alone, then two pages are next to each other") {
            fun spreads(pageCount: Int) = PageSpreads(pageCount, hasTwoPages = true).run { List(count, ::pagesOf) }
            spreads(1) shouldBe listOf(listOf(0))
            spreads(2) shouldBe listOf(listOf(0), listOf(1))
            spreads(5) shouldBe listOf(listOf(0), listOf(1, 2), listOf(3, 4))
            spreads(6) shouldBe listOf(listOf(0), listOf(1, 2), listOf(3, 4), listOf(5))
            PageSpreads(3, hasTwoPages = false).run { List(count, ::pagesOf) } shouldBe listOf(listOf(0), listOf(1), listOf(2))
        }

        test("every page is found again, and the last one counts as soon as it is seen") {
            for (pageCount in 1..8) {
                for (hasTwoPages in listOf(false, true)) {
                    val spreads = PageSpreads(pageCount, hasTwoPages)
                    repeat(pageCount) { (it in spreads.pagesOf(spreads.spreadOf(it))) shouldBe true }
                    spreads.positionOf(spreads.count - 1) shouldBe pageCount - 1
                }
            }
            PageSpreads(6, hasTwoPages = true).positionOf(1) shouldBe 1
        }

        test("the pages are described") {
            val spreads = PageSpreads(4, hasTwoPages = true)
            List(spreads.count, spreads::label) shouldBe listOf("Page 1 of 4", "Pages 2–3 of 4", "Page 4 of 4")
        }

        test("a text is turned by two pages, and a single one at its end is seen next to the one before") {
            val pages = SidePages(full = 2_500.0, visible = 1_000.0)
            pages.next(0.0, isForward = true) shouldBe 1_000.0
            pages.next(1_000.0, isForward = true) shouldBe 1_500.0
            pages.next(1_500.0, isForward = true).shouldBeNull()
            pages.next(1_500.0, isForward = false) shouldBe 1_000.0
            pages.next(1_000.0, isForward = false) shouldBe 0.0
            pages.next(0.0, isForward = false).shouldBeNull()
            pages.at(1f) shouldBe 1_500.0
            pages.at(0.7f) shouldBe 1_000.0
            pages.containing(1_900.0) shouldBe 1_000.0
        }

        test("a rounded size doesn't move the text away from its pages") {
            // 60 pages of 540.5 pixels, in a view that says it is 1080 pixels wide.
            val pages = SidePages(full = 32_430.0, visible = 1_080.0)
            var offset = 0.0
            repeat(20) { offset = pages.next(offset, isForward = true)!! }
            offset shouldBe 21_620.0
        }

        test("the text is moved to whole pages after a link") {
            val pages = SidePages(full = 5_000.0, visible = 1_000.0)
            // The left page has a margin, and a target on the right one is in the middle.
            pages.aligned(3_020.0) shouldBe 3_000.0
            pages.aligned(2_510.0) shouldBe 2_000.0
            pages.aligned(1_980.0) shouldBe 1_000.0
            pages.aligned(2_001.0).shouldBeNull()
            pages.aligned(1_999.0).shouldBeNull()
            pages.aligned(4_000.0).shouldBeNull()
        }
    })
