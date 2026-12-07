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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import uk.co.caprica.vlcj.factory.MediaPlayerFactory
import kotlin.io.path.createTempFile
import kotlin.io.path.deleteIfExists
import kotlin.io.path.writeBytes
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds

@Composable
internal actual fun rememberThemeMusicPlayer(): ThemeMusicPlayer = VlcThemeMusicPlayer

private object VlcThemeMusicPlayer : ThemeMusicPlayer {
    /** Computers don't tell. */
    override suspend fun isDataSaved(): Boolean = false

    override suspend fun play(music: ByteArray) {
        withContext(Dispatchers.IO) {
            val file = createTempFile("anystream-theme")
            try {
                file.writeBytes(music)
                playFile(file.toString())
            } finally {
                file.deleteIfExists()
            }
        }
    }

    private suspend fun playFile(path: String) {
        val factory = MediaPlayerFactory("--intf=dummy", "--quiet")
        try {
            val player = factory.mediaPlayers().newMediaPlayer()
            try {
                if (!player.media().start(path)) return
                while (player.status().isPlaying) {
                    // VLC ignores it until the sound has started.
                    player.audio().setVolume((THEME_VOLUME * 100).roundToInt())
                    delay(100.milliseconds)
                }
            } finally {
                player.controls().stop()
                player.release()
            }
        } finally {
            factory.release()
        }
    }
}
