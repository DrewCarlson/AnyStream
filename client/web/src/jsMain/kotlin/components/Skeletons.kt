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
package anystream.components

import androidx.compose.runtime.Composable
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

// They are hidden from screen readers. What contains them has the role "status" and a label.

/** An empty card of the same size. */
@Composable
internal fun PosterCardSkeleton(
    isWide: Boolean = false,
    isSquare: Boolean = false,
) {
    Div({
        classes("as-poster-card")
        if (isWide) classes("as-poster-wide")
        if (isSquare) classes("as-poster-square")
        attr("aria-hidden", "true")
    }) {
        Div({ classes("as-poster", "as-shimmer") })
        Div({ classes("as-poster-caption") }) {
            Div({ classes("as-poster-title") }) { Div({ classes("as-poster-skeleton-line", "as-shimmer") }) }
            Div({ classes("as-poster-subtitle") }) { Text("\u00A0") }
        }
    }
}

/** In place of a [MediaShelf]. */
@Composable
internal fun MediaShelfSkeleton(
    isWide: Boolean = false,
    isSquare: Boolean = false,
) {
    Div({
        classes("as-shelf")
        attr("aria-hidden", "true")
    }) {
        Div({ classes("as-section-header") }) { Div({ classes("as-poster-skeleton-line", "as-shimmer") }) }
        Div({ classes("as-shelf-items") }) { repeat(12) { PosterCardSkeleton(isWide, isSquare) } }
    }
}

/** In place of a grid of cards. */
@Composable
internal fun PosterGridSkeleton(
    count: Int = 12,
    isWide: Boolean = false,
    isSquare: Boolean = false,
) {
    Div({
        classes("as-poster-grid")
        if (isWide) classes("wide")
        attr("aria-hidden", "true")
    }) { repeat(count) { PosterCardSkeleton(isWide, isSquare) } }
}

/** In place of the line below the name of a setting. */
@Composable
internal fun HintSkeleton() {
    Div({
        classes("as-setting-hint")
        attr("aria-hidden", "true")
    }) { Span({ classes("as-hint-skeleton", "as-shimmer") }) }
}

/** In place of a paragraph or a list of short texts. */
@Composable
internal fun TextSkeleton(lines: Int = 3) {
    Div({
        classes("as-skeleton-text")
        attr("aria-hidden", "true")
    }) { repeat(lines) { Div({ classes("as-shimmer") }) } }
}
