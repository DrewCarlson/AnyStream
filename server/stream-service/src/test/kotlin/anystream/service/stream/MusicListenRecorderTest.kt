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
package anystream.service.stream

import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.MusicDao
import anystream.db.MusicListenDao
import anystream.db.TagsDao
import anystream.db.TestLibrary
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.tables.references.MUSIC_LISTEN
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private class ListenClock : Clock {
    var time = Instant.parse("2026-01-01T20:00:00Z")

    override fun now() = time
}

class MusicListenRecorderTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val clock by bindForTest({ ListenClock() })
        val recorder by bindForTest({
            val music = MusicDao(db, MetadataDao(db), TagsDao(db), MediaLinkDao(db))
            MusicListenRecorder(MusicListenDao(db, music), clock)
        })

        suspend fun startTrack(runtime: Duration): PlaybackState {
            library.addAlbum("album")
            return PlaybackState(
                id = PlaybackStateId("state"),
                mediaLinkId = MediaLinkDao(db).findByMetadataId(MetadataId("album-1"), ContentAccess.All).single().id,
                metadataId = MetadataId("album-1"),
                userId = library.addUser("user"),
                position = ZERO,
                runtime = runtime,
                createdAt = clock.time,
                updatedAt = clock.time,
            )
        }

        suspend fun MusicListening.moveTo(
            track: PlaybackState,
            position: Duration,
        ) = recorder.update(this, track.copy(position = position))

        /** Like a player that tells its position every 5 seconds. */
        suspend fun MusicListening.play(
            track: PlaybackState,
            time: Duration,
        ) = repeat((time / 5.seconds).toInt()) {
            clock.time += 5.seconds
            moveTo(track, position + 5.seconds)
        }

        fun listens(): List<Duration> =
            db
                .selectFrom(MUSIC_LISTEN)
                .orderBy(MUSIC_LISTEN.ID)
                .fetch()
                .map { it.listenedMs.milliseconds }

        test("half of a track counts once, and a long one after 4 minutes") {
            val track = startTrack(3.minutes)
            val listening = recorder.start(ZERO)
            listening.play(track, 85.seconds)
            listens().shouldBeEmpty()
            listening.play(track, 5.seconds)
            listens() shouldBe listOf(90.seconds)
            listening.play(track, 90.seconds)
            listens() shouldBe listOf(3.minutes)

            val long = track.copy(runtime = 60.minutes)
            val other = recorder.start(ZERO)
            other.play(long, 235.seconds)
            listens() shouldBe listOf(3.minutes)
            other.play(long, 5.seconds)
            listens() shouldBe listOf(3.minutes, 4.minutes)
        }

        test("skipping ahead and pauses don't count") {
            val track = startTrack(3.minutes)
            val listening = recorder.start(ZERO)
            listening.play(track, 30.seconds)
            clock.time += 5.seconds
            listening.moveTo(track, 170.seconds)
            listens().shouldBeEmpty()

            val paused = recorder.start(ZERO)
            paused.play(track, 60.seconds)
            clock.time += 10.minutes
            paused.play(track, 25.seconds)
            listens().shouldBeEmpty()
            paused.play(track, 5.seconds)
            listens() shouldBe listOf(90.seconds)
        }

        test("a repeated track counts again, going back in it doesn't") {
            val track = startTrack(3.minutes)
            val listening = recorder.start(ZERO)
            listening.play(track, 2.minutes)
            listening.moveTo(track, 10.seconds)
            listening.play(track, 170.seconds)
            listens() shouldBe listOf(290.seconds)

            listening.moveTo(track, ZERO)
            listening.play(track, 85.seconds)
            listens() shouldBe listOf(290.seconds)
            listening.play(track, 5.seconds)
            listens() shouldBe listOf(290.seconds, 90.seconds)
        }

        test("deleted listens don't come back, and playing goes on without the track") {
            val track = startTrack(3.minutes)
            val listening = recorder.start(ZERO)
            listening.play(track, 2.minutes)
            db.execute("DELETE FROM music_listen")
            listening.play(track, 30.seconds)
            listens().shouldBeEmpty()

            val other = recorder.start(ZERO)
            db.execute("DELETE FROM media_link")
            other.play(track, 2.minutes)
            db.execute("DELETE FROM user")
            other.play(track, 30.seconds)
            listens().shouldBeEmpty()
        }
    })
