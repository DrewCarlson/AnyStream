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
package anystream.ui.video

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.Log
import android.view.Display
import android.view.Window
import anystream.client.RefreshRateMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val TAG = "RefreshRateMatcher"

/** Tells 23.976 from 24. */
private const val EXACT = 0.0005

/** Loses or repeats a picture about every 40 seconds. */
private const val CLOSE = 0.0015

private val SWITCH_TIMEOUT = 2.seconds
private val SWITCH_INTERVAL = 50.milliseconds

/** Televisions show nothing for about that long after the switch. */
private val DARK_TIME = 1.5.seconds

/**
 * Switches the display to the frame rate of the video when the user has allowed that it turns black for a moment.
 * Media3 does everything that is seamless by itself.
 */
internal class RefreshRateMatcher(
    private val context: Context,
    private val mode: RefreshRateMode,
) {
    private var window: Window? = null
    private var frameRate: Double? = null

    /** The display keeps its mode for [window] until [detach]. */
    fun attach(window: Window) {
        this.window = window
        switchDisplay()
    }

    fun detach() {
        window?.preferMode(ANY_MODE)
        window = null
    }

    /** Returns when the video can be seen. */
    suspend fun match(frameRate: Double?) {
        this.frameRate = frameRate
        val target = switchDisplay() ?: return
        val isSwitched = withTimeoutOrNull(SWITCH_TIMEOUT) {
            while (window
                    ?.decorView
                    ?.display
                    ?.mode
                    ?.modeId != target
            ) {
                delay(SWITCH_INTERVAL)
            }
            true
        } == true
        if (isSwitched) delay(DARK_TIME)
    }

    /** @return the id of the mode that the display will switch to, null when it stays as it is. */
    private fun switchDisplay(): Int? {
        val window = window ?: return null
        if (mode != RefreshRateMode.ALWAYS || !context.allowsInterruptions()) return null
        val display = window.decorView.display ?: return null
        val current = display.mode.toDisplayMode()
        val target = frameRate?.let { findDisplayMode(it, current, display.supportedModes.map(Display.Mode::toDisplayMode)) }
        if (target?.id == current.id) return null
        Log.i(TAG, "Video with $frameRate fps: from ${current.refreshRate} to ${target?.refreshRate} Hz")
        window.preferMode(target?.id ?: ANY_MODE)
        return target?.id
    }
}

private const val ANY_MODE = 0

private fun Window.preferMode(id: Int) {
    if (attributes.preferredDisplayModeId != id) attributes = attributes.apply { preferredDisplayModeId = id }
}

/** Newer versions have a setting for all apps. */
private fun Context.allowsInterruptions(): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
    val preference = getSystemService(DisplayManager::class.java).matchContentFrameRateUserPreference
    return preference != DisplayManager.MATCH_CONTENT_FRAMERATE_NEVER &&
        preference != DisplayManager.MATCH_CONTENT_FRAMERATE_SEAMLESSS_ONLY
}

/** A [Display.Mode] can't be created in tests. */
internal data class DisplayMode(
    val id: Int,
    val width: Int,
    val height: Int,
    val refreshRate: Float,
)

private fun Display.Mode.toDisplayMode() = DisplayMode(modeId, physicalWidth, physicalHeight, refreshRate)

/**
 * A mode that shows every picture equally long, null when there is none. The resolution stays the same.
 * It is the [current] one when that is as good as the others.
 */
internal fun findDisplayMode(
    frameRate: Double,
    current: DisplayMode,
    supported: List<DisplayMode>,
): DisplayMode? {
    fun DisplayMode.error(): Double {
        val repeats = refreshRate / frameRate
        return if (repeats < 0.9) Double.MAX_VALUE else abs(repeats / repeats.roundToInt() - 1)
    }

    val modes = supported.filter { it.width == current.width && it.height == current.height }.sortedBy(DisplayMode::refreshRate)
    val matching = modes.filter { it.error() < EXACT }.ifEmpty { modes.filter { it.error() < CLOSE } }
    // Every television has 50 and 60 Hz. Interlaced video also has twice as many pictures as frames.
    val lowest = if (frameRate in 24.5..30.5) frameRate * 1.9 else frameRate * 0.9
    return matching.find { it.id == current.id }
        ?: matching.find { it.refreshRate >= lowest }
        ?: matching.lastOrNull()
}
