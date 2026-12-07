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

import androidx.compose.runtime.Composable
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import platform.AVFAudio.*
import platform.Foundation.NSData
import platform.Foundation.create
import platform.Network.nw_path_is_constrained
import platform.Network.nw_path_monitor_cancel
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.darwin.dispatch_get_main_queue
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.milliseconds

@Composable
internal actual fun rememberThemeMusicPlayer(): ThemeMusicPlayer = IosThemeMusicPlayer

private object IosThemeMusicPlayer : ThemeMusicPlayer {
    override suspend fun isDataSaved(): Boolean {
        val monitor = nw_path_monitor_create()
        try {
            return suspendCancellableCoroutine<Boolean> { continuation ->
                nw_path_monitor_set_queue(monitor, dispatch_get_main_queue())
                nw_path_monitor_set_update_handler(monitor) { path ->
                    if (continuation.isActive) continuation.resume(nw_path_is_constrained(path))
                }
                nw_path_monitor_start(monitor)
            }
        } finally {
            nw_path_monitor_cancel(monitor)
        }
    }

    @OptIn(BetaInteropApi::class)
    override suspend fun play(music: ByteArray) {
        val session = AVAudioSession.sharedInstance()
        // Other apps keep playing.
        if (session.otherAudioPlaying) return
        val data = music.usePinned { NSData.create(bytes = it.addressOf(0), length = music.size.toULong()) }
        withContext(Dispatchers.Main) {
            // Also silent when the phone is.
            session.setCategory(AVAudioSessionCategoryAmbient, null)
            val player = AVAudioPlayer(data = data, error = null)
            player.setVolume(THEME_VOLUME, fadeDuration = 0.0)
            try {
                player.play()
                // A call ends it.
                while (player.isPlaying()) delay(500.milliseconds)
            } finally {
                player.stop()
            }
        }
    }
}
