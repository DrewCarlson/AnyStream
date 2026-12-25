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
package anystream.ui.splash

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorNode
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.toPath

private const val STRIPES = 7

internal class LogoPart(
    val path: Path,
    val color: Color,
) {
    val bounds: Rect = path.getBounds()
    val center: Offset get() = bounds.center
}

/** The parts of the logo, which move on their own. The file has them in this order. */
internal class SplashLogo(
    image: ImageVector,
) {
    private val parts = image.root.findPaths().map { node ->
        LogoPart(
            path = node.pathData.toPath().apply { fillType = node.pathFillType },
            color = (node.fill as SolidColor).value,
        )
    }
    val popcorn: LogoPart = parts[0]
    val play: LogoPart = parts[1]
    val stripes: List<LogoPart> = parts.drop(2).take(STRIPES)
    val name: List<LogoPart> = parts.drop(2 + STRIPES)
    val nameBounds: Rect = name.map { it.bounds }.reduce { all, next ->
        Rect(minOf(all.left, next.left), minOf(all.top, next.top), maxOf(all.right, next.right), maxOf(all.bottom, next.bottom))
    }
}

private fun VectorNode.findPaths(): List<VectorPath> =
    when (this) {
        is VectorPath -> listOf(this)
        is VectorGroup -> flatMap { it.findPaths() }
    }
