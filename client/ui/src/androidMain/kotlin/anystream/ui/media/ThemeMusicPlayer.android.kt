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
import android.media.AudioManager
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.net.ConnectivityManager
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.audio.AudioFocusRequestCompat
import androidx.media3.common.audio.AudioManagerCompat
import androidx.media3.common.util.UnstableApi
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
    @OptIn(UnstableApi::class)
    private suspend fun playAlone(music: ByteArray) {
        val player = MediaPlayer()
        val end = CompletableDeferred<Unit>()
        val attributes = AudioAttributes
            .Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        val focus = AudioFocusRequestCompat
            .Builder(AudioManagerCompat.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener { change -> if (change < 0) end.complete(Unit) }
            .build()
        try {
            player.setAudioAttributes(attributes.platformAudioAttributes)
            player.setVolume(THEME_VOLUME, THEME_VOLUME)
            player.setOnPreparedListener { if (end.isActive) it.start() }
            player.setOnCompletionListener { end.complete(Unit) }
            player.setOnErrorListener { _, _, _ -> end.complete(Unit) }
            if (AudioManagerCompat.requestAudioFocus(audio, focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
            player.setDataSource(ByteArraySource(music))
            player.prepareAsync()
            end.await()
        } finally {
            player.release()
            AudioManagerCompat.abandonAudioFocusRequest(audio, focus)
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
