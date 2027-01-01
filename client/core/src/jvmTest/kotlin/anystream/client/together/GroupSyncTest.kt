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
package anystream.client.together

import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.GroupMember
import anystream.models.api.PlayerCommand
import anystream.models.api.WatchGroup
import anystream.models.api.WatchGroupId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.math.abs
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val STEP = 250L

/** All positions and times are in milliseconds. */
private class SimulatedPlayer(
    var position: Double = 0.0,
    var isPlaying: Boolean = true,
    /** How long it loads after seeking. */
    val seekTime: Long = 500,
    /** 1.001 for a clock that is too fast. */
    val rate: Double = 1.0,
    /** How exactly the position is reported. */
    val noise: Int = 0,
    val duration: Long = 3_600_000,
) {
    var speed = 1.0
    var loadsUntil = 0L
    val seeks = mutableListOf<Long>()
    val reports = mutableListOf<Boolean>()
    val speeds = mutableListOf<Float>()
    private val random = Random(1)

    fun isReady(now: Long) = now >= loadsUntil

    fun read(now: Long) =
        PlayerReading(
            position = (position + if (noise > 0) random.nextInt(-noise, noise) else 0).milliseconds,
            duration = duration.milliseconds,
            isPlaying = isPlaying,
            isReady = isReady(now),
            hasEnded = position >= duration,
        )

    fun advance(now: Long) {
        if (isPlaying && isReady(now)) position = (position + STEP * rate * speed).coerceAtMost(duration.toDouble())
    }

    fun apply(
        now: Long,
        actions: List<SyncAction>,
    ) = actions.forEach { action ->
        when (action) {
            SyncAction.Play -> {
                isPlaying = true
            }

            SyncAction.Pause -> {
                isPlaying = false
            }

            is SyncAction.Seek -> {
                position = action.position.inWholeMilliseconds.toDouble()
                loadsUntil = now + seekTime
                seeks += now
            }

            is SyncAction.AdjustSpeed -> {
                speed = action.factor.toDouble()
                speeds += action.factor
            }

            is SyncAction.Report -> {
                reports += action.isReady
            }
        }
    }
}

private fun group(
    position: Long = 0,
    time: Long = 0,
    isPlaying: Boolean = true,
    isMoving: Boolean = isPlaying,
    revision: Int = 1,
    isReady: Boolean = true,
) = WatchGroup(
    id = WatchGroupId("group"),
    metadataId = MetadataId("movie"),
    mediaLinkId = MediaLinkId("file"),
    title = "Movie",
    revision = revision,
    position = position.milliseconds,
    time = time,
    isPlaying = isPlaying,
    isMoving = isMoving,
    members = listOf(GroupMember("Anna", isYou = true, isReady = isReady)),
)

/** The server has the same time. */
private fun GroupSync.run(
    player: SimulatedPlayer,
    group: WatchGroup,
    from: Long,
    seconds: Int,
    onStep: (Long) -> Unit = {},
): Long {
    var now = from
    repeat(seconds * 4) {
        player.apply(now, update(now, now, group, player.read(now)))
        onStep(now)
        now += STEP
        player.advance(now)
    }
    return now
}

private fun distance(
    group: WatchGroup,
    player: SimulatedPlayer,
    now: Long,
): Double = abs(group.positionAt(now).inWholeMilliseconds - player.position)

class GroupSyncTest :
    FunSpec({
        test("a player that joins goes to where the others are, once") {
            val player = SimulatedPlayer(position = 5_000.0)
            val group = group(position = 600_000, isReady = false)
            val now = GroupSync().run(player, group, from = 0, seconds = 10)
            player.seeks shouldHaveSize 1
            player.reports.first() shouldBe true
            distance(group, player, now) shouldBeLessThan 600.0
        }

        test("a small difference is corrected by the speed, never by seeking") {
            val player = SimulatedPlayer(position = 100_000.0)
            val sync = GroupSync()
            val group = group(position = 100_000)
            var now = sync.run(player, group, from = 0, seconds = 5)
            player.position -= 1_500
            var fastest = 1.0
            now = sync.run(player, group, now, seconds = 60) { fastest = maxOf(fastest, player.speed) }
            player.seeks.shouldBeEmpty()
            fastest shouldBeGreaterThan 1.05
            fastest shouldBeLessThan 1.09
            player.speed shouldBe 1.0
            distance(group, player, now) shouldBeLessThan 100.0

            player.position += 1_000
            now = sync.run(player, group, now, seconds = 60)
            player.seeks.shouldBeEmpty()
            player.speed shouldBe 1.0
            distance(group, player, now) shouldBeLessThan 100.0
        }

        test("a correction that was ended by a lost connection starts again") {
            val player = SimulatedPlayer(position = 100_000.0)
            val sync = GroupSync()
            val group = group(position = 100_000)
            var now = sync.run(player, group, from = 0, seconds = 5)
            player.position -= 1_500
            now = sync.run(player, group, now, seconds = 3)
            player.speed shouldBeGreaterThan 1.0
            sync.onDisconnected()
            player.speed = 1.0
            sync.run(player, group, now, seconds = 3)
            player.speed shouldBeGreaterThan 1.0
        }

        test("a clock that is too slow and positions that jump around don't make it restless") {
            val player = SimulatedPlayer(rate = 0.9995, noise = 100)
            val group = group()
            val now = GroupSync().run(player, group, from = 0, seconds = 1_800)
            player.seeks.shouldBeEmpty()
            distance(group, player, now) shouldBeLessThan 400.0
            // About one correction of a few steps for every 400 seconds.
            player.speeds.size shouldBeLessThan 60
        }

        test("it seeks when it is far off, and learns how long that takes") {
            val player = SimulatedPlayer(seekTime = 2_000)
            val sync = GroupSync()
            val group = group()
            var now = sync.run(player, group, from = 0, seconds = 5)
            val left = (1..4).map {
                player.position -= 60_000
                now = sync.run(player, group, now, seconds = 5)
                distance(group, player, now)
            }
            player.seeks shouldHaveSize 4
            left.last() shouldBeLessThan 500.0
        }

        test("a player that is always slow doesn't seek all the time") {
            val player = SimulatedPlayer(seekTime = 6_000)
            GroupSync().run(player, group(position = 300_000), from = 0, seconds = 60)
            player.seeks.size shouldBeLessThan 5
        }

        test("the group is told about long interruptions only") {
            val player = SimulatedPlayer()
            val sync = GroupSync()
            var now = sync.run(player, group(), from = 0, seconds = 5)
            player.loadsUntil = now + 500
            now = sync.run(player, group(), now, seconds = 5)
            player.reports.filter { !it }.shouldBeEmpty()

            player.reports.clear()
            player.loadsUntil = now + 2_500
            sync.run(player, group(), now, seconds = 3)
            player.reports shouldBe listOf(false, true)
        }

        test("a report that was lost is repeated") {
            val player = SimulatedPlayer()
            GroupSync().run(player, group(isReady = false), from = 0, seconds = 10)
            player.reports shouldBe listOf(true, true, true, true)
        }

        test("all go to a new position, and tell when they are there") {
            val player = SimulatedPlayer()
            val sync = GroupSync()
            val now = sync.run(player, group(), from = 0, seconds = 5)
            player.reports.clear()
            val waiting = group(position = 900_000, time = now, isMoving = false, revision = 2, isReady = false)
            val steps = mutableListOf<Pair<Boolean, Double>>()
            sync.run(player, waiting, now, seconds = 2) { steps += player.isPlaying to player.position }
            player.seeks shouldHaveSize 1
            player.position shouldBe 900_000.0
            player.isPlaying shouldBe false
            player.reports.first() shouldBe true
        }

        test("a paused group shows the same picture") {
            val player = SimulatedPlayer(position = 10_000.0)
            GroupSync().run(player, group(position = 50_000, isPlaying = false), from = 0, seconds = 5)
            player.isPlaying shouldBe false
            player.position shouldBe 50_000.0
            player.seeks shouldHaveSize 1
        }

        test("the user pauses and plays for all, while the player isn't changed back") {
            val player = SimulatedPlayer()
            val sync = GroupSync()
            var now = sync.run(player, group(), from = 0, seconds = 5)
            player.isPlaying = false
            sync.onPlayingChanged(now, isPlaying = false, group()) shouldBe PlayerCommand.Pause
            now = sync.run(player, group(), now, seconds = 1)
            player.isPlaying shouldBe false

            val paused = group(position = now, time = now, isPlaying = false)
            now = sync.run(player, paused, now, seconds = 2)
            player.isPlaying = true
            sync.onPlayingChanged(now, isPlaying = true, paused) shouldBe PlayerCommand.Play
            sync.run(player, paused, now, seconds = 1)
            player.isPlaying shouldBe true
        }

        test("the player follows the group again when its request was lost") {
            val player = SimulatedPlayer()
            val sync = GroupSync()
            val now = sync.run(player, group(), from = 0, seconds = 5)
            player.isPlaying = false
            sync.onPlayingChanged(now, isPlaying = false, group())
            sync.run(player, group(), now, seconds = 4)
            player.isPlaying shouldBe true
        }

        test("what the group does isn't mistaken for the user") {
            val player = SimulatedPlayer()
            val sync = GroupSync()
            sync.onPlayingChanged(0, isPlaying = true, group()).shouldBeNull()
            val now = sync.run(player, group(), from = 0, seconds = 5)
            val paused = group(position = now, time = now, isPlaying = false)
            sync.update(now, now, paused, player.read(now)) shouldContain SyncAction.Pause
            sync.onPlayingChanged(now + 100, isPlaying = false, paused).shouldBeNull()
        }

        test("the user seeks for all, and the player isn't taken back") {
            val player = SimulatedPlayer()
            val sync = GroupSync()
            val now = sync.run(player, group(), from = 0, seconds = 5)
            player.position = 700_000.0
            sync.onUserSeek(now, 700.seconds, group()) shouldBe PlayerCommand.Seek(700.seconds)
            val before = player.seeks.size
            sync.run(player, group(), now, seconds = 1)
            player.seeks.size shouldBe before
            player.position shouldBeGreaterThan 700_000.0
        }

        test("nothing moves or waits at the end") {
            val player = SimulatedPlayer(position = 95_000.0, duration = 100_000)
            val sync = GroupSync()
            sync.run(player, group(position = 95_000), from = 0, seconds = 60) {
                if (player.position >= player.duration) player.isPlaying = false
            }
            player.seeks.shouldBeEmpty()
            player.reports.filter { !it }.shouldBeEmpty()
        }
    })
