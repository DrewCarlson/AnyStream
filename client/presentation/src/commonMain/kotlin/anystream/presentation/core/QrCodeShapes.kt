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
package anystream.presentation.core

private const val FINDER = 7
private const val EMBLEM_SHARE = 0.22

/** Between the emblem and the blocks around it, in blocks. */
private const val EMBLEM_SPACE = 0.6
private const val BLOCK_RADIUS = 0.5

/** The triangle in the logo's circle, around its center. Its circle has a radius of [QrCodeShapes.LOGO_RADIUS]. */
private const val LOGO_TRIANGLE =
    "M 5.4 1.3 l -8 4.6 c -1 0.6 -2.2 -0.1 -2.2 -1.3 v -9.2 c 0 -1.1 1.2 -1.9 2.2 -1.3 l 8 4.6 C 6.4 -0.7 6.4 0.7 5.4 1.3 z"

/**
 * A QR code with rounded blocks, as SVG paths in which each block has a size of 1.
 *
 * @param size how many blocks each side has.
 * @param hasEmblem covers the center with the play icon of the logo. Only for codes with error correction.
 */
class QrCodeShapes(
    val size: Int,
    hasEmblem: Boolean,
    private val isDark: (x: Int, y: Int) -> Boolean,
) {
    private val center = size / 2.0

    /** 0 without an emblem. */
    val emblemRadius: Double = if (hasEmblem) size * EMBLEM_SHARE / 2 else 0.0

    /** Around the center of the code, for [LOGO_RADIUS]. */
    val emblemTriangle: String = LOGO_TRIANGLE

    /** The small squares in three of the corners. */
    val accents: String = finders().joinToString("") { (x, y) -> roundedSquare(x + 2.0, y + 2.0, 3.0, 1.0) }

    val blocks: String =
        buildString {
            finders().forEach { (x, y) ->
                append(roundedSquare(x.toDouble(), y.toDouble(), FINDER.toDouble(), 2.2))
                append(roundedHole(x + 1.0, y + 1.0, FINDER - 2.0, 1.4))
            }
            for (y in 0 until size) {
                for (x in 0 until size) if (isBlock(x, y)) append(block(x, y))
            }
        }

    private fun finders(): List<Pair<Int, Int>> = listOf(0 to 0, size - FINDER to 0, 0 to size - FINDER)

    private fun isBlock(
        x: Int,
        y: Int,
    ): Boolean {
        if (x !in 0 until size || y !in 0 until size || !isDark(x, y)) return false
        if (finders().any { (left, top) -> x in left until left + FINDER && y in top until top + FINDER }) return false
        if (emblemRadius == 0.0) return true
        val distanceX = x + 0.5 - center
        val distanceY = y + 0.5 - center
        val covered = emblemRadius + EMBLEM_SPACE + 0.5
        return distanceX * distanceX + distanceY * distanceY > covered * covered
    }

    /** Only round where it ends, so that neighbors become one shape. */
    private fun block(
        x: Int,
        y: Int,
    ): String {
        val left = isBlock(x - 1, y)
        val right = isBlock(x + 1, y)
        val top = isBlock(x, y - 1)
        val bottom = isBlock(x, y + 1)

        fun radius(hasNeighbor: Boolean) = if (hasNeighbor) 0.0 else BLOCK_RADIUS
        return roundedRect(
            x = x.toDouble(),
            y = y.toDouble(),
            size = 1.0,
            topLeft = radius(left || top),
            topRight = radius(right || top),
            bottomRight = radius(right || bottom),
            bottomLeft = radius(left || bottom),
        )
    }

    companion object {
        const val LOGO_RADIUS = 12.5
        const val INK = 0xFF0B0C0F
        const val ACCENT = 0xFFC7081C
    }
}

private fun roundedSquare(
    x: Double,
    y: Double,
    size: Double,
    radius: Double,
): String = roundedRect(x, y, size, radius, radius, radius, radius)

private fun roundedRect(
    x: Double,
    y: Double,
    size: Double,
    topLeft: Double,
    topRight: Double,
    bottomRight: Double,
    bottomLeft: Double,
): String =
    buildString {
        fun corner(
            radius: Double,
            directionX: Int,
            directionY: Int,
        ) {
            if (radius > 0) append("a$radius $radius 0 0 1 ${radius * directionX} ${radius * directionY}")
        }
        append("M${x + topLeft} ${y}H${x + size - topRight}")
        corner(topRight, 1, 1)
        append("V${y + size - bottomRight}")
        corner(bottomRight, -1, 1)
        append("H${x + bottomLeft}")
        corner(bottomLeft, -1, -1)
        append("V${y + topLeft}")
        corner(topLeft, 1, -1)
        append("z")
    }

/** In the other direction, which cuts it out of the shape around it. */
private fun roundedHole(
    x: Double,
    y: Double,
    size: Double,
    radius: Double,
): String {
    val length = size - 2 * radius

    fun corner(
        directionX: Int,
        directionY: Int,
    ) = "a$radius $radius 0 0 0 ${radius * directionX} ${radius * directionY}"
    return "M${x + radius} $y${corner(-1, 1)}v$length${corner(1, 1)}h$length${corner(1, -1)}v${-length}${corner(-1, -1)}z"
}
