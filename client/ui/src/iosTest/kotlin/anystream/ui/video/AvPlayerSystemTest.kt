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
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionMediaServicesWereResetNotification
import platform.AVFAudio.AVAudioSessionRouteSharingPolicyLongFormAudio
import platform.AVFAudio.AVAudioSessionRouteSharingPolicyLongFormVideo
import platform.AVFoundation.AVQueuePlayer
import platform.Foundation.NSDate
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSRunLoop
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.runUntilDate
import platform.MediaPlayer.MPMediaItemPropertyAlbumTitle
import platform.MediaPlayer.MPNowPlayingInfoCenter
import platform.MediaPlayer.MPNowPlayingInfoPropertyPlaybackQueueCount
import platform.MediaPlayer.MPNowPlayingInfoPropertyPlaybackQueueIndex
import platform.MediaPlayer.MPRemoteCommandCenter
import platform.MediaPlayer.MPRemoteCommandHandlerStatusCommandFailed
import platform.MediaPlayer.MPRemoteCommandHandlerStatusNoActionableNowPlayingItem
import platform.MediaPlayer.MPRemoteCommandHandlerStatusNoSuchContent
import platform.MediaPlayer.MPRemoteCommandHandlerStatusSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals

class AvPlayerSystemTest {
    private val dataStore = object : SessionDataStore {
        override fun read(key: String): String? = null

        override fun write(
            key: String,
            value: String,
        ) = Unit

        override fun remove(key: String) = Unit
    }
    private val players = mutableListOf<AvPlayerHandle>()

    private fun createPlayer(
        isMusic: Boolean = false,
        isBook: Boolean = false,
    ) = AvPlayerHandle(
        client = AnyStreamClient(null, HttpClient(), SessionManager(dataStore), dataStore),
        isMusic = isMusic,
        isBook = isBook,
    ).also(players::add)

    private fun runMainQueue() = NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.3))

    @AfterTest
    fun cleanUp() = players.forEach(AvPlayerHandle::dispose)

    @Test
    fun showsTheAlbumAndThePlaceInTheQueue() {
        createPlayer(isMusic = true)
            .setNowPlaying(PlayerHandle.NowPlaying("Track", "Artist", album = "Album", queueIndex = 1, queueSize = 3))
        runMainQueue()

        val info = MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo.orEmpty()
        assertEquals("Album", info[MPMediaItemPropertyAlbumTitle])
        assertEquals(1L, (info[MPNowPlayingInfoPropertyPlaybackQueueIndex] as Number).toLong())
        assertEquals(3L, (info[MPNowPlayingInfoPropertyPlaybackQueueCount] as Number).toLong())
    }

    @Test
    fun usesAnotherPlayerWhenTheSystemHasLostThem() {
        val player = createPlayer(isMusic = true)
        val old = player.player
        NSNotificationCenter.defaultCenter.postNotificationName(AVAudioSessionMediaServicesWereResetNotification, null)

        assertNotEquals(old, player.player)
        assertIs<AVQueuePlayer>(player.player)
        assertEquals(player.player, player.playerLayer.player)
    }

    @Test
    fun tellsOtherDevicesThatTheSoundIsLong() {
        val session = AVAudioSession.sharedInstance()
        createPlayer(isMusic = true).system.activateAudio()
        assertEquals(AVAudioSessionRouteSharingPolicyLongFormAudio, session.routeSharingPolicy)
        createPlayer().system.activateAudio()
        assertEquals(AVAudioSessionRouteSharingPolicyLongFormVideo, session.routeSharingPolicy)
    }

    @Test
    fun onlyBooksHaveOtherSpeeds() {
        val command = MPRemoteCommandCenter.sharedCommandCenter().changePlaybackRateCommand
        createPlayer(isMusic = true, isBook = true)
        assertEquals(true, command.enabled)
        createPlayer(isMusic = true)
        assertEquals(false, command.enabled)
    }

    @Test
    fun tellsWhenACommandDoesNothing() {
        assertEquals(MPRemoteCommandHandlerStatusSuccess, findCommandStatus(canPlay = true, hasMedia = true, hasTarget = true))
        assertEquals(MPRemoteCommandHandlerStatusNoSuchContent, findCommandStatus(canPlay = true, hasMedia = true, hasTarget = false))
        assertEquals(
            MPRemoteCommandHandlerStatusNoActionableNowPlayingItem,
            findCommandStatus(canPlay = true, hasMedia = false, hasTarget = false),
        )
        assertEquals(MPRemoteCommandHandlerStatusCommandFailed, findCommandStatus(canPlay = false, hasMedia = true, hasTarget = true))
    }
}
