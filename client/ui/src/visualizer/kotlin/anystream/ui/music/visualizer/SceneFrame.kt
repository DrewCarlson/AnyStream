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

/** Immutable audio and time snapshot. The TV renderer can skip stale frames without touching player state. */
internal class SceneFrame(
    val scene: Int,
    val palette: Int,
    val phase: Float,
    val blend: Blend?,
    private val history: Array<Sound>,
    val reduced: Boolean,
) {
    fun sample(index: Int) = history[index]
}

internal class Timeline {
    private val values = Array(192) { silence }
    private var index = 0
    private var phase = 0f
    private var danceSpeed = .35f
    val drift = Drift()
    val sound get() = values[index]

    fun add(sound: Sound) {
        index = (index + 1) % values.size
        values[index] = sound
    }

    fun advance(
        seconds: Float,
        palette: Int,
        dancing: Boolean,
    ) {
        // Inertia carries the dancer through gaps between notes. Accents
        // still reach the pose and record directly from the audio bands.
        if (dancing) {
            val target = maxOf(.35f, sound.speed)
            danceSpeed += (target - danceSpeed) * (seconds / (.12f + seconds))
            phase += seconds * danceSpeed
        } else {
            phase += seconds * sound.speed
        }
        if (palette == palettes.lastIndex) drift.advance(seconds)
    }

    fun frame(
        scene: Int,
        palette: Int,
        reduced: Boolean,
    ): SceneFrame {
        // Scenes measure delays in thirtieths of a second, independent of display refresh.
        val history = Array(85) { delay -> values[(index + values.size - delay * 2) % values.size] }
        return SceneFrame(scene, palette, phase, if (palette == palettes.lastIndex) drift.blend else null, history, reduced)
    }
}

/** Keep polling audio on every vsync so an onset immediately wakes a quiet scene. */
internal class FramePacer {
    private var due = 0L
    private var quiet = 0f

    fun ready(
        now: Long,
        dt: Float,
        sound: Sound,
        reduced: Boolean,
        controlsVisible: Boolean = false,
        continuousMotion: Boolean = false,
    ): Boolean {
        val wasQuiet = quiet >= .45f
        quiet = if (maxOf(sound.low, sound.mid, sound.high) < .01f) quiet + dt else 0f
        val fps = when {
            continuousMotion && quiet >= .45f -> 30
            quiet >= 3f -> 6
            quiet >= .45f -> 15
            reduced || controlsVisible -> 30
            else -> 60
        }
        val interval = 1_000_000_000L / fps
        if (wasQuiet && quiet == 0f) due = now
        if (now + 1_000_000 < due) return false
        due = if (due == 0L || now - due >= interval / 2) now + interval else due + interval
        return true
    }
}
