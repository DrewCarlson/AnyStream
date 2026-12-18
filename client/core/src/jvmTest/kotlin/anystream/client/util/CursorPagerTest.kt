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

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CancellationException

class CursorPagerTest :
    FunSpec({
        test("load more and live refresh retain loaded depth without duplicates") {
            var rows = (10 downTo 1).toList()
            val pager = CursorPager<Int, Int> { cursor ->
                val next = rows.filter { cursor == null || it < cursor }.take(3)
                CursorPage(next, next.lastOrNull()?.takeIf { it > rows.last() })
            }
            pager.refresh()
            pager.loadMore()
            pager.state.value.items shouldBe listOf(10, 9, 8, 7, 6, 5)
            rows = listOf(11) + rows
            pager.refresh()
            pager.state.value.items shouldBe listOf(11, 10, 9, 8, 7, 6)
            repeat(5) { pager.loadMore() }
            pager.state.value.items shouldBe rows
            pager.state.value.hasMore shouldBe false
        }
        test("refresh stops when history shrinks below the loaded page count") {
            var rows = listOf(3, 2, 1)
            val pager = CursorPager<Int, Int> { cursor ->
                val page = rows.filter { cursor == null || it < cursor }.take(1)
                CursorPage(page, page.lastOrNull()?.takeIf { it > rows.last() })
            }
            pager.refresh()
            pager.loadMore()
            pager.loadMore()
            rows = listOf(4)
            pager.refresh()
            pager.state.value.items shouldBe listOf(4)
        }
        test("failed pages preserve records and the cursor for retry") {
            var fail = false
            val pager = CursorPager<Int, Int> { cursor ->
                if (fail) error("offline")
                if (cursor == null) CursorPage(listOf(2), 2) else CursorPage(listOf(1), null)
            }
            pager.refresh()
            fail = true
            pager.loadMore()
            pager.state.value.items shouldBe listOf(2)
            pager.state.value.failed shouldBe true
            fail = false
            pager.loadMore()
            pager.state.value.items shouldBe listOf(2, 1)
        }
        test("changes while a page is loaded also apply to its answer") {
            var whileLoading = {}
            val pager = CursorPager<Int, Int> {
                whileLoading()
                CursorPage(listOf(3, 2, 1), null)
            }
            pager.refresh()
            whileLoading = {
                pager.remove { it == 2 }
                pager.update { if (it == 1) 10 else it }
            }
            pager.refresh()
            pager.state.value.items shouldBe listOf(3, 10)
            whileLoading = {}
            pager.refresh()
            pager.state.value.items shouldBe listOf(3, 2, 1)
        }
        test("cancellation propagates without turning navigation into an error") {
            val pager = CursorPager<Int, Int> { throw CancellationException() }
            shouldThrow<CancellationException> { pager.refresh() }
            pager.state.value.failed shouldBe false
            pager.state.value.loading shouldBe false
        }
    })
