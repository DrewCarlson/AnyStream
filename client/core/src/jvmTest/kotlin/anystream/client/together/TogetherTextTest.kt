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
package anystream.client.together

import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.DeviceId
import anystream.models.api.GroupMember
import anystream.models.api.OnlineUser
import anystream.models.api.RemoteDevice
import anystream.models.api.RemotePlayer
import anystream.models.api.WatchGroup
import anystream.models.api.WatchGroupId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.minutes

private val player = RemotePlayer(
    mediaLinkId = MediaLinkId("file"),
    title = "Show",
    subtitle = "S1 E2",
    position = 5.minutes,
    duration = 40.minutes,
    isPlaying = true,
)

class TogetherTextTest :
    FunSpec({
        test("it is shown who the group waits for") {
            fun waitingText(
                vararg members: GroupMember,
                isPlaying: Boolean = true,
            ) = WatchGroup(
                id = WatchGroupId("group"),
                metadataId = MetadataId("movie"),
                mediaLinkId = MediaLinkId("file"),
                title = "Movie",
                revision = 1,
                position = ZERO,
                time = 0,
                isPlaying = isPlaying,
                isMoving = false,
                members = members.toList(),
            ).waitingText

            val you = GroupMember("Anna", isYou = true, isWaitedFor = true)
            val ben = GroupMember("Ben", isWaitedFor = true)
            waitingText(GroupMember("Anna"), GroupMember("Ben")) shouldBe null
            waitingText(ben, ben, GroupMember("Carla")) shouldBe "Waiting for Ben"
            waitingText(you, ben, GroupMember("Carla", isWaitedFor = true)) shouldBe "Waiting for you, Ben and Carla"
            waitingText(ben, isPlaying = false) shouldBe null
        }

        test("a device tells what it does") {
            val device = RemoteDevice(DeviceId("tv"), "TV", client = "Android TV")
            device.status shouldBe "Android TV"
            device.copy(player = player).status shouldBe "Playing Show · S1 E2"
            device.copy(player = player.copy(isPlaying = false, subtitle = null)).status shouldBe "Paused Show"
        }

        test("a few are suggested for an invitation, and all others are found by their name") {
            val users = listOf("Emil", "Anna", "Ben", "Hannah", "Carla").map { OnlineUser(UserId(it), it) }
            users.toInvite(" ").map { it.name } shouldBe listOf("Emil", "Anna", "Ben", "Hannah")
            users.toInvite(" ANNA ").map { it.name } shouldBe listOf("Anna", "Hannah")
            users.toInvite("carl").map { it.name } shouldBe listOf("Carla")
            users.toInvite("Zoe").shouldBeEmpty()
            users.emptyInviteText("Zoe") shouldBe "No one online with this name can watch this."
            emptyList<OnlineUser>().emptyInviteText("Zoe") shouldBe "No one else who can watch this is online."
        }

        test("the position moves on until the end, but not while the player waits") {
            player.positionAfter(3.minutes) shouldBe 8.minutes
            player.positionAfter(50.minutes) shouldBe 40.minutes
            player.copy(duration = ZERO).positionAfter(50.minutes) shouldBe 55.minutes
            player.copy(isPlaying = false).positionAfter(3.minutes) shouldBe 5.minutes
            player.copy(isBuffering = true).positionAfter(3.minutes) shouldBe 5.minutes
        }
    })
