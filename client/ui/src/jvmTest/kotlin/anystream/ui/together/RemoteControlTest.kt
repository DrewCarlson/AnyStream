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
package anystream.ui.together

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import anystream.models.AudioTrack
import anystream.models.MediaLinkId
import anystream.models.api.DeviceId
import anystream.models.api.PlayerCommand
import anystream.models.api.RemoteDevice
import anystream.models.api.RemotePlayer
import anystream.ui.ScreenFixture
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val player = RemotePlayer(
    mediaLinkId = MediaLinkId("file"),
    title = "Movie",
    position = 10.minutes,
    duration = 40.minutes,
    isPlaying = false,
)

class RemoteControlTest :
    FunSpec({
        fun control(
            player: RemotePlayer,
            commands: MutableList<PlayerCommand> = mutableListOf(),
        ) = ScreenFixture(hasTabs = false) {
            RemoteControl(RemoteDevice(DeviceId("tv"), "TV", player = player), TimeSource.Monotonic.markNow()) { commands += it }
        }

        test("the buttons control the other device") {
            val commands = mutableListOf<PlayerCommand>()
            control(player, commands).use { screen ->
                screen.names.shouldContainAll("Movie", "Playing on TV", "10:00", "40:00")
                listOf("Play", "Go forward 10 seconds", "Stop").forEach { name ->
                    checkNotNull(screen.node(name).config[SemanticsActions.OnClick].action).invoke()
                }
            }
            commands shouldBe listOf(PlayerCommand.Play, PlayerCommand.Seek(10.minutes + 10.seconds), PlayerCommand.Stop)
        }

        test("the arrows get past the sliders to the tracks") {
            val commands = mutableListOf<PlayerCommand>()
            val tracks = listOf(AudioTrack(0, "aac", language = "eng"), AudioTrack(1, "aac", language = "ger"))
            control(player.copy(volume = 0.5f, audioTracks = tracks, audioTrack = 1), commands).use { screen ->
                screen.focused shouldBe "Play"
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Volume"
                screen.press(Key.DirectionDown)
                screen.press(Key.DirectionCenter)
            }
            commands shouldBe listOf(PlayerCommand.SelectAudio(0))
        }

        test("the volume is sent although the finger rests before it is lifted") {
            val commands = mutableListOf<PlayerCommand>()
            control(player.copy(duration = ZERO, volume = 0.5f), commands).use { screen ->
                val slider = screen.nodes.first { SemanticsActions.SetProgress in it.config }
                screen.drag(slider.boundsInRoot.center, distance = 100f, holdFor = 3.seconds)
            }
            commands.single().shouldBeInstanceOf<PlayerCommand.SetVolume>()
        }

        test("only what the device can do is offered") {
            control(player).use { screen ->
                screen.names shouldNotContain "Volume"
                screen.names shouldNotContain "Audio"
            }
            val tracks = listOf(AudioTrack(0, "aac", language = "eng"), AudioTrack(1, "aac", language = "ger"))
            control(player.copy(isPlaying = true, volume = 0.5f, audioTracks = tracks, audioTrack = 0)).use { screen ->
                screen.names.shouldContainAll("Pause", "Volume", "Audio")
            }
        }
    })
