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
package anystream.db

import anystream.data.MetadataDbQueries
import anystream.data.UserMediaStateQueries
import anystream.data.WatchingQueries
import anystream.db.tables.references.WATCHED_MEDIA
import anystream.models.ContentAccess
import anystream.models.Descriptor
import anystream.models.ExtraType
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.StreamEncoding
import anystream.models.StreamEncodingId
import anystream.models.StreamEncodingType
import anystream.models.UserId
import anystream.models.api.MovieResponse
import anystream.models.api.TvShowResponse
import anystream.util.ObjectId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.future.await
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** Several files of a title, and files that belong to a title without being it. */
class VersionsAndExtrasTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val metadataDao by bindForTest({ MetadataDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val statesDao by bindForTest({ PlaybackStatesDao(db) })
        val watchedDao by bindForTest({ WatchedMediaDao(db) })
        val watching by bindForTest({ WatchingQueries(db, metadataDao, mediaLinkDao, statesDao) })
        val queries by bindForTest({
            val userStates = UserMediaStateQueries(db, metadataDao, statesDao, watchedDao)
            MetadataDbQueries(db, metadataDao, TagsDao(db), mediaLinkDao, statesDao, watchedDao, userStates)
        })
        val now = Clock.System.now()

        suspend fun addPosition(
            user: UserId,
            title: MetadataId,
            file: MediaLinkId,
            position: Duration = 30.minutes,
            updatedAt: Instant = now,
            runtime: Duration = 100.minutes,
        ) = statesDao.insert(
            PlaybackState(PlaybackStateId(ObjectId.next()), file, title, user, position, runtime, updatedAt, updatedAt),
        )

        suspend fun addVideo(
            file: MediaLinkId,
            width: Int,
            height: Int,
            duration: Duration = 100.minutes,
        ) = mediaLinkDao.insertStreamDetails(
            listOf(
                StreamEncoding(
                    id = StreamEncodingId(ObjectId.next()),
                    codecName = "h264",
                    type = StreamEncodingType.VIDEO,
                    width = width,
                    height = height,
                    duration = duration,
                    mediaLinkId = file,
                    default = true,
                ),
            ),
        )

        suspend fun setFile(
            file: MediaLinkId,
            column: String,
            value: Any?,
        ) = db.execute("UPDATE media_link SET $column = ? WHERE id = ?", value, file.value)

        suspend fun movie(
            user: UserId?,
            id: MetadataId = MetadataId("movie"),
        ) = queries.findMovieById(id, ContentAccess.All, includeLinks = true, includePlaybackStateForUser = user).shouldNotBeNull()

        test("lists, details and home choose the same file") {
            val (user, other) = listOf("user", "other").map { library.addUser(it) }
            val movie = library.addMovie("movie", hasFile = false)
            val (small, wide, tall) = (1..3).map { library.addFile(movie) }
            addVideo(small, 1280, 720)
            addVideo(wide, 3840, 1600)
            // Not as wide, so it has less to show.
            addVideo(tall, 1440, 1080)
            library.addFile(movie, descriptor = Descriptor.SUBTITLE)
            val libraryId = library.libraryId(MediaKind.MOVIE)

            suspend fun choices(user: UserId) =
                listOf(
                    movie(user).mediaLinks.first().id,
                    queries
                        .findMovies(ContentAccess.All, includeLinks = true, libraryId = libraryId, userId = user)
                        .mediaLinks
                        .getValue(movie)
                        .id,
                    queries
                        .findRecentlyAddedMovies(10, ContentAccess.All, user)
                        .values
                        .single()
                        ?.id,
                    mediaLinkDao.findFilesToPlay(listOf(movie), ContentAccess.All, user).first().id,
                ).distinct().single()

            choices(user) shouldBe wide
            movie(user).mediaLinks.map { it.id }.take(3) shouldBe listOf(wide, tall, small)

            // The same size, the larger file has the higher bitrate.
            val remux = library.addFile(movie)
            addVideo(remux, 3840, 1600)
            setFile(wide, "size_bytes", 5_000)
            setFile(remux, "size_bytes", 50_000)
            choices(user) shouldBe remux

            fun play(file: MediaLinkId) =
                db.execute(
                    "INSERT INTO playback_history (user_id, media_link_id, metadata_id, title, started_at, watched_ms, is_complete) " +
                        "VALUES (?, ?, 'movie', 'movie', '2026-01-01T00:00:00Z', 60000, 1)",
                    user.value,
                    file.value,
                )
            play(wide)
            play(small)
            choices(user) shouldBe small
            addPosition(user, movie, tall)
            choices(user) shouldBe tall
            movie(user).playbackState?.mediaLinkId shouldBe tall
            choices(other) shouldBe remux

            // Files that aren't ready are a last resort.
            listOf(small, wide, remux).forEach { setFile(it, "lifecycle_state", "READY") }
            choices(user) shouldBe small
            setFile(small, "missing_since", now.toString())
            choices(user) shouldBe wide
        }

        test("what a channel played neither chooses the file nor moves what is marked as watched") {
            val user = library.addUser("user")
            val show = library.addShow("show", mapOf(1 to 2), hasFile = { _, _ -> false })
            val (first, second) = (1..2).map { MetadataId("show-s1e$it") }
            val (small, large) = (1..2).map { library.addFile(first, show) }
            addVideo(small, 1280, 720)
            addVideo(large, 3840, 2160)
            val startedAt = now - 2.hours
            val state = PlaybackState(PlaybackStateId("live"), small, first, user, 100.minutes, 100.minutes, startedAt, startedAt)
            val history = PlaybackHistoryDao(db)
            history.insert(state, startedAt, watched = 100.minutes, isComplete = true, isLive = true)
            mediaLinkDao.findFilesToPlay(listOf(first), ContentAccess.All, user).first().id shouldBe large

            suspend fun marked() =
                db
                    .select(WATCHED_MEDIA.METADATA_ID)
                    .from(WATCHED_MEDIA)
                    .where(WATCHED_MEDIA.USER_ID.eq(user))
                    .fetchAsync()
                    .await()
                    .map { it.value1() }
            watchedDao.markWatched(user, first)
            db.moveWatchedMarks(small, before = listOf(first), now = listOf(second))
            marked() shouldBe listOf(first)

            history.insert(state, startedAt, watched = 100.minutes, isComplete = true)
            mediaLinkDao.findFilesToPlay(listOf(first), ContentAccess.All, user).first().id shouldBe small
            db.moveWatchedMarks(small, before = listOf(first), now = listOf(second))
            marked() shouldContain second
        }

        test("the episodes of a season and what is up next use the same file") {
            val user = library.addUser("user")
            val show = library.addShow("show", mapOf(1 to 2))
            val second = MetadataId("show-s1e2")
            val better = library.addFile(second, show)
            addVideo(better, 1920, 1080)
            watchedDao.markWatched(user, MetadataId("show-s1e1"))

            queries
                .findSeasonById(MetadataId("show-s1"), ContentAccess.All, includeLinks = true, includePlaybackStateForUser = user)
                ?.mediaLinkMap
                ?.get(second)
                ?.id shouldBe better
            queries.findShowById(show, ContentAccess.All, includePlaybackStateForUser = user)?.upNext?.mediaLinkId shouldBe better
            watching
                .findWatching(user, ContentAccess.All, watchingLimit = 10, nextUpLimit = 10)
                .nextUp
                .single()
                .upNext.mediaLinkId shouldBe better
            queries
                .findEpisodeById(MetadataId("show-s1e1"), ContentAccess.All, includePlaybackStateForUser = user)
                ?.nextPlayable
                ?.mediaLinkId shouldBe better
        }

        test("versions of the same cut share a position, other editions have their own") {
            val user = library.addUser("user")
            val movie = library.addMovie("movie", hasFile = false)
            val (hd, uhd, pal, extended, unnamed, colorized) = List(6) { library.addFile(movie) }
            listOf(hd, uhd, extended).forEach { addVideo(it, 1920, 1080) }
            addVideo(pal, 720, 576, 96.minutes)
            addVideo(unnamed, 1920, 1080, 130.minutes)
            setFile(extended, "edition", "Extended Cut")
            setFile(colorized, "version_label", "Colorized")
            // Not analyzed, so the player can find out that it is another cut.
            library.addFile(movie)
            addPosition(user, movie, extended, 20.minutes, now - 3.days)
            addPosition(user, movie, hd, 30.minutes, now - 2.days)
            addPosition(user, movie, uhd, 40.minutes, now - 1.days)

            suspend fun positions() = movie(user).filePositions.shouldNotBeNull().mapValues { (_, state) -> state.position }
            positions() shouldBe
                mapOf(hd to 40.minutes, uhd to 40.minutes, pal to 40.minutes, extended to 20.minutes)
            movie(null).filePositions.shouldNotBeNull().shouldBeEmpty()
            movie(library.addUser("other")).filePositions.shouldNotBeNull().shouldBeEmpty()

            // Positions of files that are gone come back with them.
            setFile(uhd, "missing_since", now.toString())
            positions() shouldBe mapOf(hd to 30.minutes, pal to 30.minutes, extended to 20.minutes)
            watchedDao.setWatched(user, listOf(movie), isWatched = false)
            positions().shouldBeEmpty()
        }

        test("a file with several episodes shares no position") {
            val user = library.addUser("user")
            val show = library.addShow("show", mapOf(1 to 2))
            val (first, second) = (1..2).map { MetadataId("show-s1e$it") }
            val both = library.addFile(listOf(first, second), show)
            addPosition(user, first, both)

            suspend fun positions(id: MetadataId) =
                queries
                    .findEpisodeById(id, ContentAccess.All, includeLinks = true, includePlaybackStateForUser = user)
                    ?.filePositions
                    ?.map { (file, state) -> file to state.metadataId }
            positions(first) shouldBe listOf(both to first)
            positions(second) shouldBe listOf(both to second)
        }

        test("extras are listed with their title and never played as it") {
            val user = library.addUser("user")
            val movie = library.addMovie("movie")
            val empty = library.addMovie("empty", hasFile = false)
            val interview = library.addExtra(movie, ExtraType.INTERVIEW)
            val trailer = library.addExtra(movie)
            library.addExtra(movie, ExtraType.SAMPLE)
            library.addExtra(empty)
            addVideo(interview, 1920, 1080, 12.minutes)

            movie(user).run {
                mediaLinks.size shouldBe 1
                bonusFiles.map { it.mediaLinkId } shouldBe listOf(trailer, interview)
                bonusFiles.map { it.type } shouldBe listOf(ExtraType.TRAILER, ExtraType.INTERVIEW)
                bonusFiles.map { it.runtime } shouldBe listOf(null, 12.minutes)
            }
            queries.findRecentlyAddedMovies(10, ContentAccess.All, user).keys.map { it.id } shouldBe listOf(movie)
            val libraryId = library.libraryId(MediaKind.MOVIE)
            queries.findMovies(ContentAccess.All, libraryId = libraryId).movies.map { it.id } shouldBe listOf(movie)

            val (bonus, title) = queries.findBonusFile(mediaLinkDao.findById(trailer)!!, ContentAccess.All).shouldNotBeNull()
            bonus.type shouldBe ExtraType.TRAILER
            (title as MovieResponse).movie.id shouldBe movie
            queries.findBonusFile(mediaLinkDao.findById(trailer)!!, ContentAccess(maxAge = 6)).shouldBeNull()
        }

        test("extras leave up next alone") {
            val user = library.addUser("user")
            val show = library.addShow("show", mapOf(1 to 2))

            suspend fun response() =
                queries
                    .findShowById(show, ContentAccess.All, includeLinks = true, includePlaybackStateForUser = user)
                    .shouldNotBeNull()

            suspend fun nextUp() = watching.findWatching(user, ContentAccess.All, watchingLimit = 10, nextUpLimit = 10).nextUp

            fun TvShowResponse.nextFile() = upNext?.mediaLinkId
            watchedDao.markWatched(user, MetadataId("show-s1e1"))
            val before = response()
            val home = nextUp()
            val extra = library.addExtra(show, ExtraType.OTHER)
            response().run {
                nextFile() shouldBe before.nextFile()
                userStates shouldBe before.userStates
                bonusFiles.single().mediaLinkId shouldBe extra
                mediaLinks.none { it.id == extra } shouldBe true
            }
            nextUp() shouldBe home
            watchedDao.markWatched(user, MetadataId("show-s1e2"))
            nextUp().shouldBeEmpty()

            // A show that only has extras has nothing to watch.
            val empty = library.addShow("empty", mapOf(1 to 1), hasFile = { _, _ -> false })
            library.addExtra(empty)
            queries.findShowById(empty, ContentAccess.All, includePlaybackStateForUser = user)?.upNext.shouldBeNull()
            queries.findRecentlyAddedTv(10, ContentAccess.All).map { it.id } shouldBe listOf(show)
        }
    })

private operator fun <T> List<T>.component6(): T = get(5)
