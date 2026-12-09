/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.util

import kotlinx.browser.localStorage

private const val THEME_KEY = "reader-theme"
private const val SIZE_KEY = "reader-text-size"
private const val SIZE_STEP = 10
private val SIZES = 60..250

internal enum class ReaderTheme(
    val label: String,
    val background: String,
    val text: String,
    val link: String,
) {
    DARK("Dark", "#16171a", "#d6d7da", "#8ab4f8"),
    SEPIA("Sepia", "#f4ecd8", "#433422", "#7a4a12"),
    LIGHT("Light", "#ffffff", "#1b1b1b", "#0b57d0"),
}

/** How the text of books looks on this device. */
internal data class ReaderStyle(
    val theme: ReaderTheme = ReaderTheme.DARK,
    /** In percent of the usual size. */
    val textSize: Int = 100,
) {
    val canShrink: Boolean get() = textSize > SIZES.first
    val canGrow: Boolean get() = textSize < SIZES.last

    /** On top of the styles of the book, which rarely consider other colors. */
    val css: String
        get() =
            """
            html { font-size: $textSize% !important; }
            html, body { background: ${theme.background} !important; color: ${theme.text} !important; }
            body { box-sizing: border-box; max-width: 46rem; line-height: 1.6; }
            body { margin: 0 auto !important; padding: 2rem 1.25rem !important; }
            body * { background-color: transparent !important; color: inherit !important; }
            a[href] { color: ${theme.link} !important; }
            img, svg, video { max-width: 100%; max-height: 95vh; }
            pre { white-space: pre-wrap; }
            """.trimIndent()

    fun resized(steps: Int): ReaderStyle = copy(textSize = (textSize + steps * SIZE_STEP).coerceIn(SIZES))

    fun save() {
        localStorage.setItem(THEME_KEY, theme.name)
        localStorage.setItem(SIZE_KEY, textSize.toString())
    }

    companion object {
        fun load(): ReaderStyle =
            ReaderStyle(
                theme = ReaderTheme.entries.find { it.name == localStorage.getItem(THEME_KEY) } ?: ReaderTheme.DARK,
                textSize = localStorage.getItem(SIZE_KEY)?.toIntOrNull()?.coerceIn(SIZES) ?: 100,
            )
    }
}
