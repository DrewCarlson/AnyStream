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

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.DrawTransform
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** The background of the launch screens of the systems and of the app. */
private val BACKGROUND = Color(0xFF0B0C0F)

/** The size of one unit of the logo. The launch screens of Android and iOS show the play button in the same size and place. */
private val UNIT = 2.4.dp
private const val FIRST_PLAY_SCALE = 1.7f

/** The name is smaller than next to the logo, and below it. Both in units of the logo. */
private const val NAME_SCALE = 0.35f
private const val NAME_DISTANCE = 49.6f

/** Windows beside other apps can be smaller than the logo. */
private val SMALLEST_WIDTH = 300.dp
private val SMALLEST_HEIGHT = 350.dp

private const val POPS_AT = 840f
private const val KERNELS = 6
private const val KERNEL_DELAY = 26f
private const val KERNEL_TIME = 900f
private const val KERNEL_TOP = 0.42f

private val Settle = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)
private val Unfold = CubicBezierEasing(0.2f, 1.3f, 0.4f, 1f)
private val Pop = CubicBezierEasing(0.3f, 1.7f, 0.5f, 1f)
private val Open = CubicBezierEasing(0.7f, 0f, 0.2f, 1f)
private val Rise = CubicBezierEasing(0.1f, 0.6f, 0.4f, 1f)
private val Fall = CubicBezierEasing(0.6f, 0f, 0.9f, 0.6f)

internal sealed interface SplashTimeline {
    /** When the app begins to appear. */
    val opensAt: Duration
    val end: Duration

    fun DrawScope.draw(
        logo: SplashLogo,
        millis: Float,
    )
}

/** The play button is pressed, the logo unfolds from it, and the app opens through it. */
internal data object PlayTimeline : SplashTimeline {
    override val opensAt = 1650.milliseconds
    override val end = 2210.milliseconds

    override fun DrawScope.draw(
        logo: SplashLogo,
        millis: Float,
    ) {
        val opening = progress(millis, opensAt.inWholeMilliseconds.toFloat(), (end - opensAt).inWholeMilliseconds.toFloat(), Open)
        val hole = Path().apply { addOval(Rect(size.center, radius = opening * size.center.getDistance())) }
        drawPath(
            Path().apply {
                fillType = PathFillType.EvenOdd
                addRect(Rect(Offset.Zero, size))
                addPath(hole)
            },
            BACKGROUND,
        )
        clipPath(hole, ClipOp.Difference) {
            // The launch screens don't know the size of the window.
            val fitting = lerp(1f, fittingScale, progress(millis, 480f, 360f, FastOutSlowInEasing))
            drawLogo(logo, scale = fitting * lerp(1f, 1.25f, opening)) {
                repeat(KERNELS) { drawKernel(it, logo, millis) }
                drawPopcorn(logo, progress(millis, 820f, 380f, Pop))
                logo.stripes.forEachIndexed { index, stripe ->
                    drawStripe(stripe, logo, progress(millis, 480f + index * 28f, 480f, Unfold))
                }
                drawPart(logo.play) {
                    val scale = playScale(millis)
                    scale(scale, scale, logo.play.center)
                }
            }
            drawName(logo, progress(millis, 920f, 400f, Settle), scale = fitting * lerp(1f, 1.25f, opening))
        }
    }
}

/** For everybody who doesn't want animations: the picture of the launch screen fades out. */
internal data object StillTimeline : SplashTimeline {
    override val opensAt = 300.milliseconds
    override val end = 550.milliseconds

    override fun DrawScope.draw(
        logo: SplashLogo,
        millis: Float,
    ) {
        val alpha =
            1f - progress(millis, opensAt.inWholeMilliseconds.toFloat(), (end - opensAt).inWholeMilliseconds.toFloat(), LinearEasing)
        drawRect(BACKGROUND, alpha = alpha)
        drawLogo(logo) {
            drawPart(logo.play, alpha) { scale(FIRST_PLAY_SCALE, FIRST_PLAY_SCALE, logo.play.center) }
        }
    }
}

private fun progress(
    millis: Float,
    start: Float,
    duration: Float,
    easing: Easing,
): Float = easing.transform(((millis - start) / duration).coerceIn(0f, 1f))

private fun playScale(millis: Float): Float {
    val pressed = lerp(FIRST_PLAY_SCALE, 1.4f, progress(millis, 60f, 130f, FastOutSlowInEasing))
    val released = lerp(pressed, 1.85f, progress(millis, 190f, 200f, FastOutSlowInEasing))
    return lerp(released, 1f, progress(millis, 480f, 360f, FastOutSlowInEasing))
}

private val DrawScope.fittingScale: Float
    get() = minOf(1f, size.width / SMALLEST_WIDTH.toPx(), size.height / SMALLEST_HEIGHT.toPx())

/** Draws in the units of the logo, with the play button in the center of the screen. */
private fun DrawScope.drawLogo(
    logo: SplashLogo,
    scale: Float = 1f,
    block: DrawScope.() -> Unit,
) {
    val unit = UNIT.toPx() * scale
    withTransform({
        translate(size.center.x, size.center.y)
        scale(unit, unit, Offset.Zero)
        translate(-logo.play.center.x, -logo.play.center.y)
    }) { block() }
}

private fun DrawScope.drawName(
    logo: SplashLogo,
    visible: Float,
    scale: Float,
) {
    val unit = UNIT.toPx() * scale
    withTransform({
        translate(size.center.x, size.center.y)
        scale(unit, unit, Offset.Zero)
        translate(0f, NAME_DISTANCE + 6f * (1f - visible))
        scale(NAME_SCALE, NAME_SCALE, Offset.Zero)
        translate(-logo.nameBounds.center.x, -logo.nameBounds.top)
    }) { logo.name.forEach { drawPart(it, visible.coerceIn(0f, 1f)) } }
}

private fun DrawScope.drawPart(
    part: LogoPart,
    alpha: Float = 1f,
    transform: DrawTransform.() -> Unit = {},
) = withTransform(transform) { drawPath(part.path, part.color, alpha) }

private fun DrawScope.drawStripe(
    stripe: LogoPart,
    logo: SplashLogo,
    unfolded: Float,
) {
    if (unfolded == 0f) return
    val distance = (logo.play.center - stripe.center) * (1f - unfolded)
    drawPart(stripe) {
        translate(distance.x, distance.y)
        rotate(-120f * (1f - unfolded), stripe.center)
        scale(unfolded, unfolded, stripe.center)
    }
}

private fun DrawScope.drawPopcorn(
    logo: SplashLogo,
    popped: Float,
) {
    if (popped == 0f) return
    drawPart(logo.popcorn, popped.coerceIn(0f, 1f)) {
        translate(0f, 18f * (1f - popped))
        scale(lerp(0.2f, 1f, popped), popped, logo.popcorn.bounds.bottomCenter)
    }
}

/** Popcorn that jumps out of the bucket and falls down beside it. */
private fun DrawScope.drawKernel(
    index: Int,
    logo: SplashLogo,
    millis: Float,
) {
    val time = (millis - POPS_AT - index * KERNEL_DELAY) / KERNEL_TIME
    if (time <= 0f || time >= 1f) return
    val side = if (index % 2 == 0) -1 else 1
    val x = (index - (KERNELS - 1) / 2f) * (94f / KERNELS) + side * 5f
    val y = -34f - (index * 37) % 30
    val rotation = side * (160f + index * 20f)
    val rise = Rise.transform((time / KERNEL_TOP).coerceAtMost(1f))
    val fall = Fall.transform(((time - KERNEL_TOP) / (1f - KERNEL_TOP)).coerceAtLeast(0f))
    val center = logo.popcorn.center
    val color = if (index % 4 == 0) Color(0xFFFFE9C4) else Color.White
    withTransform({
        translate(x * (0.6f * rise + 0.55f * fall), y * rise + 92f * fall)
        rotate(rotation * (rise + fall) / 2f, center)
        scale(lerp(0.3f, 1f, rise) - 0.2f * fall, lerp(0.3f, 1f, rise) - 0.2f * fall, center)
    }) {
        val alpha = rise * (1f - fall)
        val shape = Path().apply {
            addOval(Rect(center + Offset(-2f, -0.5f), radius = 3f))
            addOval(Rect(center + Offset(2f, -1.5f), radius = 3.6f))
            addOval(Rect(center + Offset(0.5f, 2.5f), radius = 3f))
        }
        drawPath(shape, color, alpha)
    }
}
