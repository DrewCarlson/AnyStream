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

import anystream.audio.musicSampleRate
import anystream.audio.readMusicSamples
import anystream.audio.startMusicTap
import anystream.audio.stopMusicTap
import anystream.ui.music.visualizer.Analyzer
import anystream.ui.music.visualizer.AudioFeed
import anystream.ui.music.visualizer.Sound
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemStatusReadyToPlay

internal class MusicTap(
    private val current: () -> AVPlayerItem?,
) : AudioFeed {
    private var item: AVPlayerItem? = null
    private var tap: COpaquePointer? = null
    private var analyzer: Analyzer? = null
    private val samples = FloatArray(8192)

    override fun poll(emit: (Sound) -> Unit) {
        val playing = current()
        if (item != playing) {
            stop()
            if (playing == null || playing.status != AVPlayerItemStatusReadyToPlay) return
            item = playing
            tap = startMusicTap(playing)
        }
        val active = tap ?: return
        val rate = musicSampleRate(active)
        if (rate < 8000) return
        val meter = analyzer?.takeIf { it.rate == rate } ?: Analyzer(rate).also { analyzer = it }
        val count = samples.usePinned { readMusicSamples(active, playing, it.addressOf(0), samples.size) }
        for (i in 0 until count) meter.push(samples[i])?.let(emit)
    }

    override fun stop() {
        tap?.let { stopMusicTap(item, it) }
        tap = null
        item = null
        analyzer = null
    }
}
