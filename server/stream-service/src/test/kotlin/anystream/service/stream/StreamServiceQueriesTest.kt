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

import anystream.db.AudiobookDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.PlaybackStatesDao
import anystream.db.SettingsDao
import anystream.db.TagsDao
import anystream.db.TestLibrary
import anystream.db.TitleSearchDao
import anystream.db.UserLimitsDao
import anystream.db.ViewingTimeDao
import anystream.db.WatchedMediaDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.models.AudioTitle
import anystream.models.MetadataId
import anystream.models.PlaybackStateId
import anystream.models.UserStreamLimits
import anystream.service.stream.viewing.ViewingTimes
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import org.jooq.DSLContext
import org.jooq.exception.DataAccessException
import java.nio.file.FileSystems
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class StreamServiceQueriesTest :
    FunSpec({
        val db: DSLContext by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val playbackStatesDao by bindForTest({ PlaybackStatesDao(db) })
        val watchedMediaDao by bindForTest({ WatchedMediaDao(db) })
        val queries by bindForTest({
            StreamServiceQueriesJooq(
                db,
                mockk(),
                playbackStatesDao,
                watchedMediaDao,
                MetadataDao(db),
                MediaLinkDao(db),
                mockk(),
                mockk(),
                TitleSearchDao(db),
                SettingsDao(db),
                mockk(),
                UserLimitsDao(db),
                mockk(),
                mockk(),
                mockk(),
                AudiobookDao(db, TagsDao(db), MediaLinkDao(db)),
                ViewingTimes(ViewingTimeDao(db)),
                PreRollVideos(SettingsDao(db), FileSystems.getDefault()),
            )
        })

        test("the smaller limit applies outside the home") {
            val user = library.addUser("user")

            suspend fun limits(isAtHome: Boolean) = queries.fetchLimits(user, isAtHome).run { maxBitrate to isBitrateRemote }

            suspend fun setRemoteLimit(value: String) =
                db.execute("UPDATE setting SET value = ? WHERE key = 'streaming.remote_max_mbps'", value) shouldBe 1

            limits(isAtHome = false) shouldBe (null to false)
            setRemoteLimit("6")
            limits(isAtHome = true) shouldBe (null to false)
            limits(isAtHome = false) shouldBe (6_000_000 to true)
            UserLimitsDao(db).save(user, UserStreamLimits(maxStreams = 2, maxBitrate = 8_000_000, allowsEncoding = false))
            limits(isAtHome = true) shouldBe (8_000_000 to false)
            limits(isAtHome = false) shouldBe (6_000_000 to true)
            UserLimitsDao(db).save(user, UserStreamLimits(maxBitrate = 3_000_000))
            limits(isAtHome = false) shouldBe (3_000_000 to false)
            listOf("2.5", "2,5").forEach { value ->
                setRemoteLimit(value)
                limits(isAtHome = false) shouldBe (2_500_000 to true)
            }
            setRemoteLimit("many")
            limits(isAtHome = false) shouldBe (3_000_000 to false)
        }

        test("music and audiobooks have a title, an artist and a cover") {
            library.addAlbum("album", artist = "Artist")
            queries.fetchAudioTitle(MetadataId("album-1")) shouldBe AudioTitle("album-1", "Artist", MetadataId("album"))
            val book = library.addAudiobook("book")
            queries.fetchAudioTitle(book) shouldBe AudioTitle("book", "book-author", book)
            queries.fetchAudioTitle(MetadataId("other")).shouldBeNull()
        }

        test("a position that can't be stored isn't taken for one that doesn't exist") {
            val movie = library.addMovie("movie")
            library.addPosition(library.addUser("user"), movie, 5.minutes, Clock.System.now())
            val state = playbackStatesDao.all().single()
            queries.updatePlaybackState(state.id, 6.minutes) shouldBe true
            queries.updatePlaybackState(PlaybackStateId("other"), 6.minutes) shouldBe false
            db.execute("CREATE TRIGGER fail_update BEFORE UPDATE ON playback_state BEGIN SELECT RAISE(ABORT, 'full'); END")
            shouldThrow<DataAccessException> { queries.updatePlaybackState(state.id, 7.minutes) }
        }

        test("finishing a file marks all of its episodes") {
            val user = library.addUser("user")
            val show = library.addShow("show", mapOf(1 to 3), hasFile = { _, episode -> episode > 1 })
            val episodes = (1..3).map { MetadataId("show-s1e$it") }
            val file = library.addFile(episodes.take(2), show)
            val now = Clock.System.now()
            // An older position in another file of the second episode.
            library.addPosition(user, episodes[1], updatedAt = now - 1.hours)
            library.addPosition(user, episodes[0], 99.minutes, now)

            queries.fetchTitleIds(file) shouldBe episodes.take(2)
            queries.completePlayback(playbackStatesDao.all().single { it.mediaLinkId == file }) shouldBe true

            val watchedAt = watchedMediaDao.findWatchedAt(user, episodes)
            watchedAt.keys shouldBe episodes.take(2).toSet()
            watchedAt.values.distinct().size shouldBe 1
            playbackStatesDao.all().shouldBeEmpty()
        }
    })
