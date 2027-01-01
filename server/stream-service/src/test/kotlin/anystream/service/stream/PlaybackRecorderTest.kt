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

import anystream.db.PlaybackDetails
import anystream.db.PlaybackHistoryDao
import anystream.db.TestLibrary
import anystream.db.TitleTracks
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.tables.references.PLAYBACK_HISTORY
import anystream.models.AudioFormat
import anystream.models.ClientCapabilities
import anystream.models.ContentAccess
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlayableFormat
import anystream.models.PlaybackMethod
import anystream.models.PlaybackReason
import anystream.models.PlaybackRequest
import anystream.models.TrackPreferences
import anystream.models.UserId
import anystream.models.UserStreamLimits
import anystream.models.api.HistoryEntry
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.engine.spec.tempfile
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.future.await
import java.nio.file.FileSystems
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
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
                every { filePath } returns tempfile(suffix = ".mkv").path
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

        test("an entry tells where and how it was played, without the pause at its end") {
            val user = setUp()
            val formats = PlayableFormat(setOf("mkv"), audio = listOf(AudioFormat("aac")))
            val request = PlaybackRequest(capabilities = ClientCapabilities(direct = listOf(formats)))
            val session = service.startPlayback(file, user, emptySet(), request, isAtHome = false)
            session.device = "Living room"
            session.client = "Android TV"
            session.play(2.minutes)
            val end = clock.time
            clock.time += 3.minutes
            service.updatePosition(session, session.state.position - 1.seconds)

            suspend fun details() =
                db
                    .selectFrom(PLAYBACK_HISTORY)
                    .fetchAsync()
                    .await()
                    .single()
                    .run { listOf(endedAt, device, client, isRemote, method, reasons) }
            details() shouldBe listOf(end, "Living room", "Android TV", true, PlaybackMethod.DIRECT, null)

            // The most that the server had to do counts, and the device on which it started.
            val recorder = PlaybackRecorder(history, clock)
            val state = session.state
            val recording = recorder.start(state, session.recording, emptyList())

            suspend fun play(details: PlaybackDetails) {
                clock.time += 5.seconds
                recorder.update(recording, state.copy(position = recording.state.position + 5.seconds), details)
            }
            play(PlaybackDetails("Phone", "Android", false, PlaybackMethod.HLS_FULL, setOf(PlaybackReason.VIDEO_CODEC), 720))
            play(PlaybackDetails("Phone", "Android", false, PlaybackMethod.HLS_COPY, setOf(PlaybackReason.CONTAINER), 1080))
            details() shouldBe listOf(clock.time, "Living room", "Android TV", true, PlaybackMethod.HLS_FULL, "VIDEO_CODEC")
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

        test("going on after a long pause of an open player starts another entry") {
            val session = start(setUp())
            session.play(2.minutes)
            clock.time += 20.minutes
            session.play(1.minutes)
            entries().single().watched shouldBe 3.minutes
            clock.time += 3.hours
            val again = clock.time
            session.play(2.minutes)
            entries().map { it.watched } shouldBe listOf(2.minutes, 3.minutes)
            entries().first().startedAt shouldBe again

            // The credits still belong to what was finished before the pause.
            service.updatePosition(session, 95.minutes)
            session.play(30.seconds)
            clock.time += 3.hours
            session.play(1.minutes)
            entries() shouldHaveSize 2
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

        test("what is watched on a channel has its own entry from where somebody joined") {
            val user = setUp()
            start(user).also { it.play(2.minutes) }.let { service.closeSession(it) }

            suspend fun tune(
                position: Duration,
                replaces: PlayerSession? = null,
            ): PlayerSession {
                val request = PlaybackRequest(replaces = replaces?.token, channelId = "channel", startPosition = position)
                return service.startPlayback(file, user, emptySet(), request, isAtHome = true)
            }
            val late = tune(40.minutes)
            late.play(50.seconds)
            entries().single().watched shouldBe 2.minutes
            // Another quality.
            val next = tune(late.state.position, replaces = late)
            next.play(2.minutes)
            entries().map { it.watched } shouldBe listOf(2.minutes + 50.seconds, 2.minutes)
            service.closeSession(next)

            start(user).play(1.minutes)
            entries().map { it.watched } shouldBe listOf(2.minutes + 50.seconds, 3.minutes)
            db
                .select(PLAYBACK_HISTORY.IS_LIVE)
                .from(PLAYBACK_HISTORY)
                .orderBy(PLAYBACK_HISTORY.ID)
                .fetchAsync()
                .await()
                .map { it.value1() } shouldBe listOf(false, true)
        }

        test("joining a channel for the end doesn't finish what it plays") {
            val user = setUp()
            val request = PlaybackRequest(channelId = "channel", startPosition = 93.minutes)
            val late = service.startPlayback(file, user, emptySet(), request, isAtHome = true)
            late.play(5.minutes)
            entries().single().run { isComplete to watched } shouldBe (false to 5.minutes)
            service.closeSession(late)
            clock.time += 1.hours

            val whole = service.startPlayback(file, user, emptySet(), request.copy(startPosition = 2.minutes), isAtHome = true)
            whole.play(97.minutes)
            entries().first().run { isComplete to watched } shouldBe (true to 97.minutes)
            // The same movie again.
            val again = service.startPlayback(
                file,
                user,
                emptySet(),
                request.copy(startPosition = Duration.ZERO, replaces = whole.token),
                isAtHome = true,
            )
            again.play(2.minutes)
            entries().map { it.watched } shouldBe listOf(2.minutes, 97.minutes, 5.minutes)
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
