/*
 * AnyStream
 * Copyright (C) 2022 AnyStream Maintainers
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
package anystream.ui.media

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.net.ConnectivityManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal actual fun rememberThemeMusicPlayer(): ThemeMusicPlayer {
    val context = LocalContext.current.applicationContext
    return remember(context) { AndroidThemeMusicPlayer(context) }
}

private class AndroidThemeMusicPlayer(
    context: Context,
) : ThemeMusicPlayer {
    private val network = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    override suspend fun isDataSaved(): Boolean =
        network.isActiveNetworkMetered &&
            network.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED

    override suspend fun play(music: ByteArray) {
        // Other apps keep playing.
        if (!audio.isMusicActive) withContext(Dispatchers.Main) { playAlone(music) }
    }

    /** Until the end, or until something else plays. */
    @Suppress("DEPRECATION")
    private suspend fun playAlone(music: ByteArray) {
        val player = MediaPlayer()
        val end = CompletableDeferred<Unit>()
        val focusListener = AudioManager.OnAudioFocusChangeListener { change -> if (change < 0) end.complete(Unit) }
        try {
            player.setAudioAttributes(
                AudioAttributes
                    .Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            player.setVolume(THEME_VOLUME, THEME_VOLUME)
            player.setOnPreparedListener { if (end.isActive) it.start() }
            player.setOnCompletionListener { end.complete(Unit) }
            player.setOnErrorListener { _, _, _ -> end.complete(Unit) }
            val focus = audio.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
            if (focus != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
            player.setDataSource(ByteArraySource(music))
            player.prepareAsync()
            end.await()
        } finally {
            player.release()
            audio.abandonAudioFocus(focusListener)
        }
    }
}

private class ByteArraySource(
    private val data: ByteArray,
) : MediaDataSource() {
    override fun getSize(): Long = data.size.toLong()

    override fun readAt(
        position: Long,
        buffer: ByteArray,
        offset: Int,
        size: Int,
    ): Int {
        if (position >= data.size) return -1
        val start = position.toInt()
        val count = minOf(size, data.size - start)
        data.copyInto(buffer, offset, start, start + count)
        return count
    }

    override fun close() = Unit
}
