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
package anystream.models.api

private const val SIZE_STEP = 10
private val SIZES = 60..250
private const val BASE_SIZE = 16
private const val LINE_HEIGHT = 1.6

/**
 * The text goes on to the right, where two columns are as wide as the window. The gap between them is as wide as both margins
 * together, and the last element gives the last column its margin. Text that is read from the right stays as it is.
 *
 * The margin of a target makes a link move the text to its beginning, otherwise it would only have to be visible somewhere.
 */
private const val TWO_PAGES_CSS = """
@media (min-width: 600px) and (orientation: landscape) {
html:not([dir="rtl"]) body:not([dir="rtl"]) {
position: static !important; width: auto !important; max-width: none !important;
height: 100vh !important; min-height: 0 !important; max-height: none !important;
columns: auto 2 !important; column-gap: 2.5rem !important; column-fill: auto !important; column-rule: none !important;
}
html:not([dir="rtl"]) body:not([dir="rtl"])::after {
content: "" !important; display: block !important; width: calc(100% + 1.25rem) !important; height: 1px !important; margin: -1px 0 0 !important;
}
img, svg, video { max-height: calc(100vh - 5rem) !important; break-inside: avoid; }
:target { break-inside: avoid; scroll-margin-right: 100vw !important; }
}
"""

enum class ReaderTheme(
    val label: String,
    val background: String,
    val text: String,
    val link: String,
) {
    DARK("Dark", "#16171a", "#d6d7da", "#8ab4f8"),
    SEPIA("Sepia", "#f4ecd8", "#433422", "#7a4a12"),
    LIGHT("Light", "#ffffff", "#1b1b1b", "#0b57d0"),
}

/** How the text of books looks on a device. */
data class ReaderStyle(
    val theme: ReaderTheme = ReaderTheme.DARK,
    /** In percent of the usual size. */
    val textSize: Int = 100,
    /** Next to each other like in a printed book, where there is room for it. Also of comics. */
    val hasTwoPages: Boolean = false,
) {
    val canShrink: Boolean get() = textSize > SIZES.first
    val canGrow: Boolean get() = textSize < SIZES.last

    /** Asks the server for a chapter that already looks like this, see [parse]. */
    val query: String get() = "theme=${theme.name}&size=$textSize" + if (hasTwoPages) "&columns=2" else ""

    /** On top of the styles of the book, which rarely consider other colors. */
    val css: String
        get() =
            """
            html { font-size: $textSize% !important; }
            html, body { background: ${theme.background} !important; color: ${theme.text} !important; }
            body { box-sizing: border-box; max-width: 46rem; line-height: $LINE_HEIGHT; }
            body { margin: 0 auto !important; padding: 2rem 1.25rem !important; }
            body * { background-color: transparent !important; color: inherit !important; }
            a[href] { color: ${theme.link} !important; }
            img, svg, video { max-width: 100%; max-height: 95vh; }
            pre { white-space: pre-wrap; }
            """.trimIndent() + if (hasTwoPages) "\n$TWO_PAGES_CSS" else ""

    /** Of the text in the pixels of a web page, headings and pictures can be higher. */
    val lineHeight: Float get() = (BASE_SIZE * textSize / 100.0 * LINE_HEIGHT).toFloat()

    fun resized(steps: Int): ReaderStyle = copy(textSize = (textSize + steps * SIZE_STEP).coerceIn(SIZES))

    companion object {
        /** For somebody who reads from the sofa. */
        val Television = ReaderStyle(textSize = 150)

        /** Null without a known [theme]. */
        fun parse(
            theme: String?,
            size: String?,
            columns: String? = null,
        ): ReaderStyle? {
            val found = ReaderTheme.entries.find { it.name == theme } ?: return null
            return ReaderStyle(found, size?.toIntOrNull()?.coerceIn(SIZES) ?: 100, hasTwoPages = columns == "2")
        }
    }
}
