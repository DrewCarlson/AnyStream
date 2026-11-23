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

import anystream.client.AnyStreamClient
import anystream.client.SessionDataStore
import anystream.client.SessionManager
import io.ktor.client.HttpClient
import platform.AVFAudio.AVAudioSessionInterruptionNotification
import platform.AVFAudio.AVAudioSessionInterruptionOptionKey
import platform.AVFAudio.AVAudioSessionInterruptionOptionShouldResume
import platform.AVFAudio.AVAudioSessionInterruptionTypeBegan
import platform.AVFAudio.AVAudioSessionInterruptionTypeEnded
import platform.AVFAudio.AVAudioSessionInterruptionTypeKey
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.numberWithUnsignedLong
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AvPlayerInterruptionTest {
    private val dataStore = object : SessionDataStore {
        override fun read(key: String): String? = null

        override fun write(
            key: String,
            value: String,
        ) = Unit

        override fun remove(key: String) = Unit
    }
    private val player = AvPlayerHandle(AnyStreamClient(null, HttpClient(), SessionManager(dataStore), dataStore))
        // There is no app in tests that could be visible.
        .apply { isInBackground.value = true }

    @AfterTest
    fun cleanUp() = player.dispose()

    private fun interrupt(
        type: ULong,
        options: ULong = 0uL,
    ) = NSNotificationCenter.defaultCenter.postNotificationName(
        aName = AVAudioSessionInterruptionNotification,
        `object` = null,
        userInfo = mapOf(
            AVAudioSessionInterruptionTypeKey to NSNumber.numberWithUnsignedLong(type),
            AVAudioSessionInterruptionOptionKey to NSNumber.numberWithUnsignedLong(options),
        ),
    )

    private fun begin() = interrupt(AVAudioSessionInterruptionTypeBegan)

    private fun end() = interrupt(AVAudioSessionInterruptionTypeEnded, AVAudioSessionInterruptionOptionShouldResume)

    @Test
    fun continuesAfterACall() {
        begin()
        assertFalse(player.playWhenReadyFlow.value)
        end()
        assertTrue(player.playWhenReadyFlow.value)
    }

    /** By the sleep timer, the user or because headphones were disconnected. */
    @Test
    fun staysPausedWhenItWasPausedDuringACall() {
        begin()
        player.pause()
        end()
        assertFalse(player.playWhenReadyFlow.value)
    }
}
