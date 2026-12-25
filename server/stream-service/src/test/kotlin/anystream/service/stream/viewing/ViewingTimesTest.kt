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
package anystream.service.stream.viewing

import anystream.db.HouseholdDao
import anystream.db.PlaybackHistoryDao
import anystream.db.TestLibrary
import anystream.db.UserDao
import anystream.db.ViewingTimeDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.createUserObject
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.PLAYBACK_HISTORY
import anystream.models.AuthSource
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.UserId
import anystream.models.api.ViewingDay
import anystream.models.api.ViewingLimits
import anystream.service.stream.PlayerSession
import anystream.service.stream.StreamService
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.reactive.awaitFirst
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private class FakeClock : Clock {
    /** 21:00 on a Monday in Berlin. */
    var time = Instant.parse("2026-01-05T20:00:00Z")

    override fun now() = time
}

class ViewingTimesTest :
    FunSpec({
        val db by bindTestDatabase()
        val clock by bindForTest({ FakeClock() })
        val times by bindForTest({ ViewingTimes(ViewingTimeDao(db), clock) })
        val oneHour = ViewingLimits(List(7) { ViewingDay(maxMinutes = 60) }, "Europe/Berlin")

        suspend fun insertOwner(): UserId = UserDao(db).insertUser(createUserObject(0), setOf(Permission.ViewCollection)).id

        suspend fun insertProfile(): UserId {
            val profile = createUserObject(1).copy(passwordHash = null, authSource = AuthSource.MANAGED, householdId = insertOwner())
            return HouseholdDao(db).insertProfile(profile, ContentAccess.All).shouldNotBeNull().id
        }

        test("only managed profiles have limits") {
            times.find(insertOwner()).shouldBeNull()
        }

        test("the days start at midnight in the time zone of the household") {
            val profile = insertProfile()
            times
                .find(profile)
                .shouldNotBeNull()
                .left
                .shouldBeNull()
            times.saveLimits(profile, oneHour)
            times.addWatched(profile, 20.minutes)
            times.addWatched(profile, 5.seconds).shouldNotBeNull().toViewingTime().run {
                limits shouldBe oneHour
                timeZone shouldBe "Europe/Berlin"
                watchedMinutes shouldBe 20
                minutesLeft shouldBe 40
            }

            clock.time += 2.hours + 59.minutes
            times.find(profile).shouldNotBeNull().watched shouldBe 20.minutes + 5.seconds
            clock.time += 1.minutes
            times.find(profile).shouldNotBeNull().left shouldBe 60.minutes
        }

        test("each day of the week has its limits") {
            val profile = insertProfile()
            times.saveLimits(profile, oneHour.copy(days = oneHour.days.toMutableList().also { it[1] = ViewingDay(maxMinutes = 0) }))
            times
                .find(profile)
                .shouldNotBeNull()
                .message
                .shouldBeNull()
            clock.time += 12.hours
            times
                .find(profile)
                .shouldNotBeNull()
                .message
                .shouldNotBeNull() shouldContain "any watch time today"
        }

        test("more time can be added again and again") {
            val profile = insertProfile()
            times.saveLimits(profile, oneHour)
            times.addWatched(profile, 60.minutes).shouldNotBeNull().minutesLeft shouldBe 0
            times.extend(profile, 15.minutes).shouldNotBeNull().minutesLeft shouldBe 15
            times.extend(profile, 30.minutes).shouldNotBeNull().minutesLeft shouldBe 45
            times.addWatched(profile, 10.minutes).shouldNotBeNull().minutesLeft shouldBe 35
        }

        test("what was watched offline counts") {
            val profile = insertProfile()
            TestLibrary(db).addMovie("movie")
            val file = db
                .select(MEDIA_LINK.ID)
                .from(MEDIA_LINK)
                .awaitFirst()
                .value1()
                .shouldNotBeNull()
            times.saveLimits(profile, oneHour)

            suspend fun play(startedAt: Instant) =
                PlaybackHistoryDao(db).saveOffline(
                    state = PlaybackState(
                        id = PlaybackStateId("state"),
                        mediaLinkId = file,
                        metadataId = MetadataId("movie"),
                        userId = profile,
                        position = 30.minutes,
                        runtime = 100.minutes,
                        createdAt = startedAt,
                        updatedAt = startedAt,
                    ),
                    startedAt = startedAt,
                    watched = 25.minutes,
                    sentStartedAt = startedAt,
                    sentUpdatedAt = startedAt + 25.minutes,
                )
            play(clock.time - 2.hours)
            play(clock.time - 24.hours)
            times.addWatched(profile, 5.minutes).shouldNotBeNull().minutesLeft shouldBe 30
            // Without the history as well.
            db.deleteFrom(PLAYBACK_HISTORY).awaitFirst()
            times.find(profile).shouldNotBeNull().minutesLeft shouldBe 30
        }

        test("players at the same time use the time once, and all of them end") {
            val profile = insertProfile()
            times.saveLimits(profile, oneHour)

            fun player(playing: Boolean) =
                mockk<PlayerSession>(relaxed = true) {
                    every { state } returns mockk { every { userId } returns profile }
                    every { isPlaying(any()) } returns playing
                }
            val players = listOf(player(true), player(true), player(false))
            val service = mockk<StreamService> {
                every { findVideoSessions() } returns players
                coEvery { closeSession(any(), any()) } returns Unit
            }
            val monitor = ViewingTimeMonitor(service, times)

            monitor.update(56.minutes, clock.time)
            players.forEach { player -> verify { player.viewingMinutesLeft = 4 } }
            coVerify(exactly = 0) { service.closeSession(any(), any()) }

            monitor.update(4.minutes, clock.time)
            players.forEach { player -> coVerify { service.closeSession(player, match { "is up" in it }) } }
        }

        test("nothing counts while everything is paused") {
            val profile = insertProfile()
            val player = mockk<PlayerSession>(relaxed = true) {
                every { state } returns mockk { every { userId } returns profile }
                every { isPlaying(any()) } returns false
            }
            val service = mockk<StreamService> { every { findVideoSessions() } returns listOf(player) }
            ViewingTimeMonitor(service, times).update(5.minutes, clock.time)
            times.find(profile).shouldNotBeNull().watched shouldBe 0.minutes
            verify { player.viewingMinutesLeft = null }
        }
    })
