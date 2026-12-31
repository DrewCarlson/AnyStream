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

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** Which pages of a comic or a PDF are seen at once. With two of them the cover is alone, like in a printed book. */
data class PageSpreads(
    val pageCount: Int,
    val hasTwoPages: Boolean,
) {
    val count: Int get() = if (hasTwoPages && pageCount > 0) pageCount / 2 + 1 else pageCount

    /** From the first to the last one, in the order they are read. */
    fun pagesOf(spread: Int): List<Int> =
        when {
            !hasTwoPages || spread == 0 -> listOf(spread)
            else -> listOf(spread * 2 - 1, spread * 2).filter { it < pageCount }
        }

    fun spreadOf(page: Int): Int = if (hasTwoPages) (page + 1) / 2 else page

    /** The page to go on with. The last one counts as soon as it is seen. */
    fun positionOf(spread: Int): Int = pagesOf(spread).run { if (last() == pageCount - 1) last() else first() }

    fun label(spread: Int): String {
        val pages = pagesOf(spread)
        return if (pages.size == 1) "Page ${pages[0] + 1} of $pageCount" else "Pages ${pages[0] + 1}–${pages[1] + 1} of $pageCount"
    }
}

/** The sizes of a view are rounded. */
private const val EDGE = 0.01

/** In pixels, of the sizes that a view tells. */
private const val ROUNDING = 4.0

/**
 * Where two pages of a text begin, of which only the ones at the left edge of the view are seen. A chapter can end with a left page,
 * which is then seen next to the one before.
 *
 * @param full the width of the whole chapter.
 */
class SidePages(
    full: Double,
    visible: Double,
) {
    private val end = (full - visible).coerceAtLeast(0.0)

    /** Of two pages. The chapter consists of whole ones, so it doesn't matter how the view was rounded. */
    private val width = if (visible > 0) full / (full / visible * 2).roundToInt().coerceAtLeast(2) * 2 else 1.0

    /** Null when the chapter ends there. */
    fun next(
        offset: Double,
        isForward: Boolean,
    ): Double? {
        val place = offset / width
        return if (isForward) {
            if (offset >= end - EDGE * width) null else ((floor(place + EDGE) + 1) * width).coerceAtMost(end)
        } else {
            if (place <= EDGE) null else ((ceil(place - EDGE) - 1) * width).coerceAtLeast(0.0)
        }
    }

    /** @param part of the chapter, from 0 to 1. */
    fun at(part: Float): Double = if (part >= 1f) end else containing(part * end)

    /** The beginning of what contains the [place]. */
    fun containing(place: Double): Double = (floor(place / width + EDGE) * width).coerceIn(0.0, end)

    /** A link moves the text to where its target begins, which can be on the right page. Null when nothing has to be moved. */
    fun aligned(offset: Double): Double? {
        val isAligned = abs(offset - (offset / width).roundToInt() * width) <= ROUNDING || offset >= end - EDGE * width
        return if (isAligned) null else (floor(offset / width) * width).coerceIn(0.0, end)
    }
}
