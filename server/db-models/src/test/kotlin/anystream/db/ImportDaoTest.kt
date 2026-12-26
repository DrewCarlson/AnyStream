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

import anystream.db.tables.references.IMPORTED_PLAYLIST
import anystream.db.tables.references.IMPORTED_STATE
import anystream.db.tables.references.PLAYBACK_STATE
import anystream.db.tables.references.USER_LIST
import anystream.db.tables.references.USER_LIST_ITEM
import anystream.db.tables.references.WATCHED_MEDIA
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.UserId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.maps.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private const val SERVER = "server"

class ImportDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val dao by bindForTest({ ImportDao(db) })
        val states by bindForTest({ PlaybackStatesDao(db) })
        val watchlist by bindForTest({ WatchlistDao(db) })
        val playlists by bindForTest({ PlaylistDao(db) })
        val time = Instant.parse("2024-05-01T20:00:00Z")

        fun position(
            minutes: Int = 30,
            updatedAt: Instant = time,
            fileName: String? = null,
        ) = ImportedPosition(minutes.minutes, 100.minutes, fileName, updatedAt)

        fun findWatched(): Map<String, Instant> = db.selectFrom(WATCHED_MEDIA).fetch().associate { it.metadataId.value to it.watchedAt }

        suspend fun findWatchlist(user: UserId) = watchlist.findTitles(user, ContentAccess.All).map { it.id.value }

        test("titles, episodes and files can be found, but no extras and no music") {
            val movie = library.addMovie("movie")
            val show = library.addShow("show", mapOf(1 to 2))
            library.addExtra(movie)
            library.addAlbum("album")
            db.execute("UPDATE metadata SET tmdb_id = 7, imdb_id = 'tt7' WHERE id = 'movie'")

            val titles = dao.findTitles().associateBy { it.id }
            titles.keys shouldBe setOf(movie, show)
            titles.getValue(movie).run { Triple(isShow, tmdbId, imdbId) } shouldBe Triple(false, 7, "tt7")
            titles.getValue(show).isShow shouldBe true
            dao.findEpisodes(show) shouldBe mapOf((1 to 1) to MetadataId("show-s1e1"), (1 to 2) to MetadataId("show-s1e2"))
            dao.findFiles().map { it.titleId to it.isShow } shouldContainExactlyInAnyOrder
                listOf(movie to false, show to true, show to true)
        }

        test("episodes are found by their default number while the show has another order") {
            val show = library.addShow("show", mapOf(1 to 2))
            db.execute("UPDATE metadata SET remote_id = 'wire:tv:1-2-5' WHERE id = 'show-s1e1'")
            // Not one of a provider.
            db.execute("UPDATE metadata SET remote_id = 'show-2' WHERE id = 'show-s1e2'")
            dao.findEpisodes(show) shouldBe mapOf((2 to 5) to MetadataId("show-s1e1"), (1 to 2) to MetadataId("show-s1e2"))
        }

        test("episodes that only a file tells aren't found by a number of another order") {
            val show = library.addShow("show", mapOf(1 to 3))
            db.execute("UPDATE metadata SET remote_id = 'wire:tv:1-1-2' WHERE id = 'show-s1e1'")
            // The one of the provider is right when both have the number.
            dao.findEpisodes(show) shouldBe mapOf((1 to 2) to MetadataId("show-s1e1"), (1 to 3) to MetadataId("show-s1e3"))
            db.execute("INSERT INTO show_order (metadata_id, applied_order) VALUES ('show', 'dvd')")
            dao.findEpisodes(show) shouldBe mapOf((1 to 2) to MetadataId("show-s1e1"))
        }

        test("the newest time that something was watched stays") {
            val user = library.addUser("user")
            val (older, newer, unknown) = listOf("older", "newer", "unknown").map { library.addMovie(it) }
            db.execute("INSERT INTO watched_media VALUES ('user', 'older', ?)", "${time - 1.days}")
            db.execute("INSERT INTO watched_media VALUES ('user', 'newer', ?)", "${time + 1.days}")
            library.addPosition(user, older, updatedAt = time - 2.days)
            library.addPosition(user, unknown, updatedAt = time)

            val watched = mapOf(older to time, newer to time, unknown to UNKNOWN_IMPORT_TIME)
            dao.saveWatched(user, SERVER, watched, isPreview = true) shouldBe 2
            findWatched().size shouldBe 2
            db.fetchCount(IMPORTED_STATE) shouldBe 0

            dao.saveWatched(user, SERVER, watched, isPreview = false) shouldBe 2
            findWatched() shouldContainExactly
                mapOf("older" to time, "newer" to time + 1.days, "unknown" to UNKNOWN_IMPORT_TIME)
            states.all().map { it.metadataId } shouldBe listOf(unknown)
        }

        test("what a user undid doesn't come back until it is watched again") {
            val user = library.addUser("user")
            val movie = library.addMovie("movie")
            dao.saveWatched(user, SERVER, mapOf(movie to time), isPreview = false) shouldBe 1
            db.deleteFrom(WATCHED_MEDIA).execute()

            dao.saveWatched(user, SERVER, mapOf(movie to time), isPreview = false) shouldBe 0
            findWatched().size shouldBe 0
            dao.saveWatched(user, "another server", mapOf(movie to time), isPreview = true) shouldBe 1
            dao.saveWatched(user, SERVER, mapOf(movie to time + 1.days), isPreview = false) shouldBe 1
            findWatched() shouldContainExactly mapOf("movie" to time + 1.days)
        }

        test("what was marked as unwatched or removed since stays so") {
            val user = library.addUser("user")
            val (unwatched, removed) = listOf("unwatched", "removed").map { library.addMovie(it) }
            val watchedDao = WatchedMediaDao(db)
            watchedDao.setWatched(user, listOf(unwatched), isWatched = false)
            watchedDao.removePositions(user, listOf(removed))

            dao.saveWatched(user, SERVER, mapOf(unwatched to time), isPreview = false) shouldBe 0
            dao.savePositions(user, SERVER, mapOf(removed to position()), isPreview = false) shouldBe 0
            findWatched().size shouldBe 0
            states.all().shouldBeEmpty()
        }

        test("positions replace older ones, and are left out when AnyStream knows something newer") {
            val user = library.addUser("user")
            val (older, newer, watched, new) = listOf("older", "newer", "watched", "new").map { library.addMovie(it) }
            library.addPosition(user, older, 10.minutes, time - 1.days)
            library.addPosition(user, newer, 20.minutes, time + 1.days)
            db.execute("INSERT INTO watched_media VALUES ('user', 'watched', ?)", "${time + 1.days}")

            val positions = listOf(older, newer, watched, new).associateWith { position() }
            dao.savePositions(user, SERVER, positions, isPreview = true) shouldBe 2
            states.all().size shouldBe 2
            repeat(2) { dao.savePositions(user, SERVER, positions, isPreview = false) shouldBe if (it == 0) 2 else 0 }
            states.all().map { Triple(it.metadataId, it.position, it.updatedAt) } shouldContainExactlyInAnyOrder listOf(
                Triple(older, 30.minutes, time),
                Triple(newer, 20.minutes, time + 1.days),
                Triple(new, 30.minutes, time),
            )
        }

        test("a position belongs to the file with the same name, and waits for one") {
            val user = library.addUser("user")
            val movie = library.addMovie("movie")
            val other = library.addFile(movie)
            val missing = library.addMovie("missing", hasFile = false)
            db.execute("UPDATE media_link SET file_path = '/other/Movie 4K.mkv' WHERE id = ?", other.value)

            val positions = mapOf(movie to position(fileName = "movie 4k.mkv"), missing to position())
            dao.savePositions(user, SERVER, positions, isPreview = false) shouldBe 1
            states.all().map { it.mediaLinkId } shouldBe listOf(other)

            library.addFile(missing)
            dao.savePositions(user, SERVER, positions, isPreview = false) shouldBe 1
            states.all().map { it.metadataId } shouldContainExactlyInAnyOrder listOf(movie, missing)
        }

        test("a file with several episodes has only the latest position") {
            val user = library.addUser("user")
            val show = library.addShow("show", mapOf(1 to 2), hasFile = { _, _ -> false })
            val episodes = listOf("show-s1e1", "show-s1e2").map(::MetadataId)
            library.addFile(episodes, show)
            val positions = mapOf(episodes[0] to position(10), episodes[1] to position(20, time + 1.minutes))
            dao.savePositions(user, SERVER, positions, isPreview = false) shouldBe 1
            states.all().single().run { metadataId to position } shouldBe (episodes[0] to 20.minutes)
        }

        test("titles are added to the watchlist once") {
            val user = library.addUser("user")
            val movies = listOf("a", "b", "c").map { library.addMovie(it) }
            watchlist.add(user, movies[1], ContentAccess.All)
            dao.saveWatchlist(user, SERVER, movies, isPreview = true) shouldBe 2
            findWatchlist(user) shouldBe listOf("b")
            dao.saveWatchlist(user, SERVER, movies, isPreview = false) shouldBe 2
            findWatchlist(user) shouldBe listOf("c", "a", "b")

            watchlist.remove(user, movies[0], ContentAccess.All)
            dao.saveWatchlist(user, SERVER, movies + library.addMovie("d"), isPreview = false) shouldBe 1
            findWatchlist(user) shouldBe listOf("d", "c", "b")
        }

        test("ratings of AnyStream stay, and a removed one doesn't come back") {
            val user = library.addUser("user")
            val (rated, new) = listOf("rated", "new").map { library.addMovie(it) }
            val ratings = UserRatingDao(db)
            ratings.set(user, rated, 3, ContentAccess.All)

            dao.saveRatings(user, SERVER, mapOf(rated to 8, new to 9), isPreview = true) shouldBe 1
            ratings.find(user, new) shouldBe null
            dao.saveRatings(user, SERVER, mapOf(rated to 8, new to 9), isPreview = false) shouldBe 1
            listOf(rated, new).map { ratings.find(user, it) } shouldBe listOf(3, 9)

            ratings.set(user, new, null, ContentAccess.All)
            dao.saveRatings(user, SERVER, mapOf(rated to 8, new to 9), isPreview = false) shouldBe 0
            ratings.find(user, new) shouldBe null
        }

        test("a playlist gets what is new, and stays deleted") {
            val user = library.addUser("user")
            val movies = listOf("a", "b", "c").map { library.addMovie(it) }

            suspend fun save(
                titles: List<MetadataId>,
                isPreview: Boolean = false,
            ) = dao.savePlaylist(user, SERVER, "1", "Evening", titles, isPreview)

            fun findItems() =
                db
                    .selectFrom(USER_LIST_ITEM)
                    .orderBy(USER_LIST_ITEM.POSITION)
                    .fetch()
                    .map { it.metadataId.value }

            save(movies.take(2), isPreview = true) shouldBe 2
            db.fetchCount(USER_LIST) shouldBe 0
            save(movies.take(2)) shouldBe 2
            val playlist = playlists.findAll(user, ContentAccess.All).single()
            playlist.name shouldBe "Evening"
            findItems() shouldBe listOf("a", "b")

            db.execute("DELETE FROM user_list_item WHERE metadata_id = 'a'")
            save(movies) shouldBe 1
            findItems() shouldBe listOf("b", "c")
            save(movies) shouldBe 0

            playlists.delete(user, playlist.id)
            save(movies + library.addMovie("d")) shouldBe 0
            db.fetchCount(USER_LIST) shouldBe 0
        }

        test("a title that was removed after it was matched is left out") {
            val user = library.addUser("user")
            val movie = library.addMovie("movie")
            val removed = MetadataId("removed")
            dao.saveWatched(user, SERVER, mapOf(removed to time, movie to time), isPreview = false) shouldBe 1
            dao.savePositions(user, SERVER, mapOf(removed to position()), isPreview = false) shouldBe 0
            dao.saveWatchlist(user, SERVER, listOf(removed, movie), isPreview = false) shouldBe 1
            dao.savePlaylist(user, SERVER, "1", "Evening", listOf(removed), isPreview = false) shouldBe 0
            findWatched() shouldContainExactly mapOf("movie" to time)
        }

        test("a deleted user leaves nothing behind") {
            val user = library.addUser("user")
            val movie = library.addMovie("movie")
            dao.saveWatched(user, SERVER, mapOf(movie to time), isPreview = false)
            dao.savePositions(user, SERVER, mapOf(movie to position(updatedAt = time + 1.days)), isPreview = false)
            dao.savePlaylist(user, SERVER, "1", "Evening", listOf(movie), isPreview = false)
            db.execute("DELETE FROM user WHERE id = 'user'")
            listOf(IMPORTED_STATE, IMPORTED_PLAYLIST, WATCHED_MEDIA, PLAYBACK_STATE, USER_LIST)
                .filter { db.fetchCount(it) > 0 }
                .shouldBeEmpty()
        }
    })
