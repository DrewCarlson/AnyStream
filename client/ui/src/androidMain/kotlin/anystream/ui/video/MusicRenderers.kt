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
@file:OptIn(UnstableApi::class)

package anystream.ui.video

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import anystream.ui.music.visualizer.Analyzer
import anystream.ui.music.visualizer.AudioFeed
import anystream.ui.music.visualizer.Sound
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue

/** Observe decoded music without copying or changing the buffers delivered to the output. */
internal class MusicRenderers(
    context: Context,
) : DefaultRenderersFactory(context),
    AudioFeed {
    private class Frame(
        val due: Long,
        val sound: Sound,
    )

    @Volatile private var pending: ArrayBlockingQueue<Frame>? = null

    override fun poll(emit: (Sound) -> Unit) {
        val frames = pending ?: ArrayBlockingQueue<Frame>(180).also { pending = it }
        val now = System.nanoTime()
        while (true) {
            val frame = frames.peek() ?: break
            if (frame.due > now) break
            frames.poll()?.let { emit(it.sound) }
        }
    }

    override fun stop() {
        pending = null
    }

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioOutputPlaybackParameters: Boolean,
    ): AudioSink {
        val sink = requireNotNull(super.buildAudioSink(context, enableFloatOutput, enableAudioOutputPlaybackParameters))
        return object : ForwardingAudioSink(sink) {
            private var channels = 0
            private var encoding = 0
            private var rate = 0
            private var analyzer: Analyzer? = null
            private var session: ArrayBlockingQueue<Frame>? = null
            private var retry = false

            override fun configure(config: AudioSink.AudioSinkConfig) {
                super.configure(config)
                channels = config.format.channelCount
                rate = config.format.sampleRate
                encoding = config.format.pcmEncoding
                analyzer = null
            }

            override fun flush() {
                super.flush()
                retry = false
                analyzer = null
                session?.clear()
            }

            override fun handleBuffer(
                buffer: ByteBuffer,
                presentationTimeUs: Long,
                encodedAccessUnitCount: Int,
            ): Boolean {
                val frames = pending
                if (frames != null && !retry && channels > 0 && rate >= 8000) {
                    if (session !== frames) {
                        session = frames
                        analyzer = null
                    }
                    analyze(buffer, presentationTimeUs, frames)
                }
                retry = !super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
                return !retry
            }

            private fun analyze(
                buffer: ByteBuffer,
                time: Long,
                frames: ArrayBlockingQueue<Frame>,
            ) {
                val meter = analyzer ?: Analyzer(rate).also { analyzer = it }
                // The decoder runs ahead of the speakers. Date each window against the output clock.
                val position = getCurrentPositionUs(false)
                val lead = if (position == AudioSink.CURRENT_POSITION_NOT_SET) 0 else (time - position).coerceIn(0, 1_000_000)
                val start = System.nanoTime() + lead * 1000
                meter.readPcm(buffer, encoding, channels) { n, level ->
                    frames.offer(Frame(start + n * 1_000_000_000 / rate, level))
                }
            }
        }
    }
}

/** Absolute reads leave the decoder's position, limit and byte order intact. */
internal inline fun Analyzer.readPcm(
    buffer: ByteBuffer,
    encoding: Int,
    channels: Int,
    emit: (sample: Long, sound: Sound) -> Unit,
) {
    val bytes = when (encoding) {
        C.ENCODING_PCM_8BIT -> 1
        C.ENCODING_PCM_16BIT -> 2
        C.ENCODING_PCM_24BIT -> 3
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
        else -> return
    }
    var index = buffer.position()
    val stride = channels * bytes
    var n = 0L
    while (index <= buffer.limit() - stride) {
        var mono = 0f
        for (channel in 0 until channels) {
            mono += when (encoding) {
                C.ENCODING_PCM_FLOAT -> buffer.getFloat(index)
                C.ENCODING_PCM_8BIT -> ((buffer.get(index).toInt() and 255) - 128) / 128f
                else -> buffer.getShort(index + bytes - 2) / 32768f
            }
            index += bytes
        }
        n++
        val level = push(mono / channels) ?: continue
        emit(n, level)
    }
}
