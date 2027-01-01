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
package anystream.music

import anystream.ui.music.visualizer.Analyzer
import anystream.ui.music.visualizer.Timeline
import org.w3c.dom.HTMLMediaElement
import kotlin.math.roundToInt

/** A media element can only be bound once, even across changes of track or canvas. */
internal class MusicSpectrum {
    private var context: dynamic = null
    private var tap: dynamic = null
    private val connected = mutableSetOf<HTMLMediaElement>()
    private val samples = FloatArray(4096)
    private lateinit var analyzer: Analyzer
    private var last = 0.0

    // Enter from a user gesture. Never route playback through a suspended context.
    fun enable() {
        if (context == null) {
            context = js("new AudioContext()")
            last = 0.0
            analyzer = Analyzer(context.sampleRate)
            tap = context.createAnalyser()
            tap.fftSize = samples.size
        }
        resume()
    }

    fun resume() {
        if (context != null && context.state != "running") context.resume().catch { _: dynamic -> Unit }
    }

    private fun attach(element: HTMLMediaElement?) {
        if (element == null || element in connected) return
        val url = element.currentSrc
        if (!url.startsWith("blob:") && !url.startsWith(kotlinx.browser.window.location.origin + "/")) return
        val source = context.createMediaElementSource(element)
        source.connect(context.destination)
        source.connect(tap)
        connected.add(element)
    }

    fun sample(
        timeline: Timeline,
        current: HTMLMediaElement?,
        next: HTMLMediaElement?,
    ) {
        if (context == null || context.state != "running") return
        attach(current)
        attach(next)
        // Both decks contribute during a crossfade. Only analyse the new tail of the rolling buffer.
        val now: Double = context.currentTime
        val count = ((now - last) * analyzer.rate).roundToInt().coerceIn(0, samples.size)
        if (count == 0) return
        last = now
        tap.getFloatTimeDomainData(samples)
        for (i in samples.size - count until samples.size) analyzer.push(samples[i])?.let(timeline::add)
    }

    fun close() {
        if (context != null) context.close()
        connected.clear()
        context = null
        tap = null
    }
}
