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
package anystream.ui.music.visualizer

// A single late frame (window resize, GC, resume) must not change the scene.
// Learn a separate budget per scene and keep it stable until the user retries Auto.
internal class Detail(
    private val mode: Mode,
) {
    enum class Mode { Auto, Light, Full }

    private var current = -1
    private val slow = BooleanArray(titles.size)
    private var frames = 0
    private var late = 0
    private var stalled = 0

    fun reduced(
        scene: Int,
        frameSeconds: Float,
    ): Boolean {
        if (mode != Mode.Auto) return mode == Mode.Light
        if (scene != current) {
            current = scene
            frames = 0
            late = 0
            stalled = 0
        } else if (!slow[scene] && frameSeconds > 0f) {
            // React sooner on devices that are struggling to reach even 20 fps.
            stalled = if (frameSeconds >= .05f) stalled + 1 else 0
            if (stalled >= 8) slow[scene] = true
            frames++
            if (frameSeconds > .025f) late++
            if (frames == 90) {
                if (late >= 54) slow[scene] = true
                frames = 0
                late = 0
            }
        }
        return slow[scene]
    }
}
