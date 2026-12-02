/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.service.devices

import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.DeviceId
import anystream.models.api.WatchGroupId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds

private val ANNA = DeviceKey(UserId("anna"), DeviceId("phone"))
private val BEN = DeviceKey(UserId("ben"), DeviceId("phone"))

private fun member(name: String) = GroupTimeline.Member(name, "Phone", MediaLinkId("file"))

private fun title(id: String) = GroupTitle(MetadataId(id), id, null)

/** Both play since the start. */
private fun playingGroup(): GroupTimeline =
    GroupTimeline(WatchGroupId("group"), title("movie"), 10.seconds, isPlaying = true, now = 0).apply {
        join(ANNA, member("Anna"), 0)
        join(BEN, member("Ben"), 0)
        report(ANNA, 1, isReady = true, now = 0)
        report(BEN, 1, isReady = true, now = 0)
    }

class GroupTimelineTest :
    FunSpec({
        test("the time starts with the first player, others don't stop it by joining") {
            val group = GroupTimeline(WatchGroupId("group"), title("movie"), 10.seconds, isPlaying = true, now = 0)
            group.join(ANNA, member("Anna"), 0)
            group.positionAt(5_000) shouldBe 10.seconds
            group.report(ANNA, 1, isReady = true, now = 5_000) shouldBe true
            group.positionAt(7_000) shouldBe 12.seconds
            group.join(BEN, member("Ben"), 7_000)
            group.positionAt(8_000) shouldBe 13.seconds
        }

        test("everybody waits for a player that loads") {
            val group = playingGroup()
            group.report(BEN, 1, isReady = false, now = 5_000)
            group.positionAt(9_000) shouldBe 15.seconds
            group.toWatchGroup(ANNA, 9_000).waitingFor.map { it.name } shouldContainExactly listOf("Ben")
            group.report(BEN, 1, isReady = true, now = 9_000)
            group.positionAt(10_000) shouldBe 16.seconds
        }

        test("nobody waits forever") {
            val group = playingGroup()
            group.report(BEN, 1, isReady = false, now = 5_000)
            group.update(35_000).shouldBeNull()
            group.update(35_001).shouldNotBeNull().shouldBeEmpty()
            group.isMoving shouldBe true
            // It can interrupt the others again only after it was ready.
            group.report(BEN, 1, isReady = true, now = 40_000)
            group.report(BEN, 1, isReady = false, now = 41_000)
            group.isMoving shouldBe false
        }

        test("a member that is ready can go on without the others") {
            val group = playingGroup()
            group.report(BEN, 1, isReady = false, now = 5_000)
            group.play(BEN, 6_000) shouldBe false
            group.play(ANNA, 6_000) shouldBe true
            group.positionAt(7_000) shouldBe 16.seconds
        }

        test("the time stands still while paused, however long it is") {
            val group = playingGroup()
            group.pause(5_000) shouldBe true
            group.pause(5_500) shouldBe false
            group.positionAt(100_000) shouldBe 15.seconds
            group.report(BEN, 1, isReady = false, now = 10_000)
            group.update(90_000).shouldBeNull()
            group.play(ANNA, 100_000) shouldBe true
            group.update(100_001).shouldBeNull()
            group.isMoving shouldBe false
        }

        test("all have to be ready again after seeking") {
            val group = playingGroup()
            group.seek(60.seconds, 5_000)
            group.isMoving shouldBe false
            // It was sent before the player knew about it.
            group.report(ANNA, 1, isReady = true, now = 5_100) shouldBe false
            group.report(ANNA, 2, isReady = true, now = 6_000) shouldBe true
            group.isMoving shouldBe false
            group.report(BEN, 2, isReady = true, now = 7_000)
            group.positionAt(8_000) shouldBe 61.seconds
        }

        test("a lost connection doesn't stop the others and can come back") {
            val group = playingGroup()
            group.disconnect(BEN, 5_000)
            group.positionAt(20_000) shouldBe 30.seconds
            group.reconnect(BEN, 20_000)
            group.positionAt(21_000) shouldBe 31.seconds
            group.update(60_000).shouldBeNull()
            group.keys shouldContainExactly setOf(ANNA, BEN)

            group.disconnect(BEN, 60_000)
            group.update(90_001).shouldNotBeNull().keys shouldContainExactly setOf(BEN)
            group.keys shouldContainExactly setOf(ANNA)
        }

        test("the others go on when the first one leaves, also while they waited for it") {
            val group = playingGroup()
            group.report(ANNA, 1, isReady = false, now = 5_000)
            group.leave(ANNA, 8_000).shouldNotBeNull().name shouldBe "Anna"
            group.positionAt(9_000) shouldBe 16.seconds
            group.leave(ANNA, 9_000).shouldBeNull()
        }

        test("those who can't see a new title leave") {
            val group = playingGroup()
            group.open(title("next"), mapOf(ANNA to MediaLinkId("next")), 5_000) shouldContainExactly setOf(BEN)
            group.revision shouldBe 2
            group.positionAt(9_000) shouldBe ZERO
            group.toWatchGroup(ANNA, 9_000).mediaLinkId shouldBe MediaLinkId("next")
        }

        test("the names of devices are only for their user") {
            playingGroup().toWatchGroup(ANNA, 0).members.map { it.device to it.isYou } shouldBe listOf("Phone" to true, null to false)
        }
    })
