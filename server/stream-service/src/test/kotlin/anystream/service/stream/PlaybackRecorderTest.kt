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
package anystream.service.stream

import anystream.db.PlaybackHistoryDao
import anystream.db.TestLibrary
import anystream.db.TitleTracks
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.models.ContentAccess
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackRequest
import anystream.models.TrackPreferences
import anystream.models.UserId
import anystream.models.UserStreamLimits
import anystream.models.api.HistoryEntry
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.nio.file.FileSystems
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private class FakeClock : Clock {
    var time = Instant.parse("2026-01-01T20:00:00Z")

    override fun now() = time
}

/** Whole sessions of [StreamService], whose players report their position every 5 seconds. */
class PlaybackRecorderTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val clock by bindForTest({ FakeClock() })
        val history by bindForTest({ PlaybackHistoryDao(db) })
        val movie = MetadataId("movie")
        val file = MediaLinkId("link")

        val service by bindForTest({
            val link = mockk<MediaLink> {
                every { id } returns file
                every { filePath } returns "/movie.mkv"
                every { metadataId } returns movie
                every { rootMetadataId } returns null
                every { mediaKind } returns MediaKind.MOVIE
                every { extraType } returns null
            }
            val queries = mockk<StreamServiceQueries>(relaxed = true) {
                coEvery { fetchMediaLink(any(), any()) } returns link
                coEvery { fetchPlaybackState(any(), any()) } returns null
                coEvery { fetchLatestPosition(any(), any(), any()) } returns null
                coEvery { fetchRelatedFiles(any(), any()) } returns emptyList()
                coEvery { fetchTrackPreferences(any()) } returns TrackPreferences()
                coEvery { fetchTitleTracks(any(), any()) } returns TitleTracks()
                coEvery { fetchLimits(any(), any()) } returns StreamLimits(UserId("user"), UserStreamLimits())
            }
            val probe = mockk<MediaFileProbe> {
                coEvery { probeFile(any(), any()) } returns
                    MediaInfo(setOf("matroska"), 100.minutes, video = null, audio = MediaInfo.AudioTrack(0, "aac"), container = "mkv")
            }
            StreamService(
                queries,
                probe,
                TranscodeSessionManager(FakeEncoder()),
                mockk(relaxed = true),
                PlaybackRecorder(history, clock),
                mockk(),
                tempdir().toPath(),
                FileSystems.getDefault(),
            )
        })

        suspend fun setUp(): UserId {
            library.addMovie("movie")
            return library.addUser("user")
        }

        suspend fun start(
            user: UserId,
            replaces: PlayerSession? = null,
        ) = service.startPlayback(file, user, emptySet(), PlaybackRequest(replaces = replaces?.token), isAtHome = true)

        suspend fun PlayerSession.play(
            time: Duration,
            speed: Double = 1.0,
        ) = repeat((time / 5.seconds).toInt()) {
            clock.time += 5.seconds
            service.updatePosition(this, state.position + 5.seconds * speed)
        }

        suspend fun entries(user: UserId = UserId("user")): List<HistoryEntry> = history.find(user, ContentAccess.All, limit = 50).entries

        test("what is played for less than a minute isn't remembered") {
            val user = setUp()
            val session = start(user)
            session.play(55.seconds)
            service.updatePosition(session, 50.minutes)
            service.closeSession(session)
            entries().shouldBeEmpty()
        }

        test("only the time that something was playing counts") {
            val user = setUp()
            val startedAt = clock.time
            val session = start(user)
            session.play(2.minutes)
            entries().single().run {
                title shouldBe "movie"
                watched shouldBe 2.minutes
                isComplete shouldBe false
                this.startedAt shouldBe startedAt
            }

            clock.time += 3.minutes
            session.play(1.minutes)
            entries().single().watched shouldBe 3.minutes

            // Forward and back again.
            clock.time += 5.seconds
            service.updatePosition(session, 60.minutes)
            clock.time += 5.seconds
            service.updatePosition(session, 10.minutes)
            session.play(1.minutes)
            entries().single().watched shouldBe 4.minutes + 5.seconds

            // Another position is chosen while it is paused.
            clock.time += 1.minutes
            service.updatePosition(session, 40.minutes)
            entries().single().watched shouldBe 4.minutes + 20.seconds
        }

        test("a higher speed doesn't make it longer") {
            val user = setUp()
            val session = start(user)
            session.play(10.minutes, speed = 2.0)
            session.state.position shouldBe 20.minutes
            entries().single().watched shouldBe 10.minutes
        }

        test("a clock that is changed adds nothing") {
            val user = setUp()
            val session = start(user)
            session.play(1.minutes)
            clock.time -= 60.minutes
            service.updatePosition(session, session.state.position + 5.seconds)
            session.play(1.minutes)
            entries().single().watched shouldBe 2.minutes
        }

        test("another quality or track continues the entry") {
            val user = setUp()
            val first = start(user)
            first.play(40.seconds)
            val second = start(user, replaces = first)
            service.closeSession(first)
            second.play(40.seconds)
            entries().single().watched shouldBe 80.seconds

            // The previous player can also be gone already.
            service.closeSession(second)
            clock.time += 3.seconds
            val third = start(user, replaces = second)
            third.play(1.minutes)
            entries().single().watched shouldBe 140.seconds

            // During the credits.
            service.updatePosition(third, 92.minutes)
            val fourth = start(user, replaces = third)
            service.closeSession(third)
            service.updatePosition(fourth, 92.minutes)
            fourth.play(1.minutes)
            entries().single().isComplete shouldBe true
        }

        test("a short break continues the entry and a long one starts another") {
            val user = setUp()
            start(user).also { it.play(2.minutes) }.let { service.closeSession(it) }
            clock.time += 20.minutes
            start(user).also { it.play(2.minutes) }.let { service.closeSession(it) }
            entries().single().watched shouldBe 4.minutes
            clock.time += 31.minutes
            start(user).play(2.minutes)
            entries().map { it.watched } shouldBe listOf(2.minutes, 4.minutes)
        }

        test("what was watched to the end is another entry the next time") {
            val user = setUp()
            val session = start(user)
            session.play(2.minutes)
            service.updatePosition(session, 95.minutes)
            entries().single().isComplete shouldBe true
            service.closeSession(session)
            start(user).play(2.minutes)
            entries().map { it.isComplete } shouldBe listOf(false, true)
        }

        test("going back after the end keeps the entry finished") {
            val user = setUp()
            val session = start(user)
            session.play(95.minutes)
            service.updatePosition(session, 0.minutes)
            session.play(2.minutes)
            entries().single().run { isComplete to watched } shouldBe (true to 97.minutes)
            service.closeSession(session)
            start(user).play(2.minutes)
            entries().map { it.isComplete } shouldBe listOf(false, true)
        }

        test("the end can be played before there is an entry") {
            val session = start(setUp())
            clock.time += 5.seconds
            service.updatePosition(session, 99.minutes)
            session.play(30.seconds)
            service.updatePosition(session, 10.minutes)
            session.play(1.minutes)
            entries().single().isComplete shouldBe true
        }

        test("looking at the end doesn't finish the entry") {
            val session = start(setUp())
            session.play(2.minutes)
            clock.time += 5.seconds
            service.updatePosition(session, 95.minutes)
            entries().single().isComplete shouldBe true
            clock.time += 5.seconds
            service.updatePosition(session, 2.minutes)
            session.play(1.minutes)
            entries().single().isComplete shouldBe false
        }

        test("two players and two users have their own entries") {
            val user = setUp()
            val other = library.addUser("other")
            val players = listOf(start(user), start(user), start(other))
            players.forEach { it.play(2.minutes) }
            entries(user) shouldHaveSize 2
            entries(other).single().watched shouldBe 2.minutes

            // The token of another user doesn't continue their entry.
            start(other, replaces = players.first()).play(1.minutes)
            entries(user).map { it.watched } shouldBe listOf(2.minutes, 2.minutes)
        }

        test("a deleted entry doesn't come back while it is still playing") {
            val user = setUp()
            val session = start(user)
            session.play(2.minutes)
            history.deleteAll(user)
            session.play(5.minutes)
            entries().shouldBeEmpty()
            val replacing = start(user, replaces = session)
            replacing.play(5.minutes)
            entries().shouldBeEmpty()

            service.closeSession(replacing)
            start(user).play(2.minutes)
            entries().single().watched shouldBe 2.minutes
        }

        test("playback goes on when its title or user is removed") {
            val user = setUp()
            val session = start(user)
            db.execute("DELETE FROM media_link")
            db.execute("DELETE FROM metadata")
            session.play(2.minutes)
            entries().shouldBeEmpty()

            library.addMovie("movie")
            db.execute("DELETE FROM user")
            session.play(1.minutes)
            entries().shouldBeEmpty()
            session.state.position shouldBe 3.minutes
        }
    })
