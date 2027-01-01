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

import anystream.models.ContentAccess
import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.StreamEncodingType
import anystream.models.UserId
import anystream.models.VideoResolution
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class LibraryFiltersTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val metadataDao by bindForTest({ MetadataDao(db) })
        val watchedDao by bindForTest({ WatchedMediaDao(db) })

        fun time(seconds: Long) = Instant.fromEpochSeconds(1_700_000_000 + seconds)

        suspend fun ids(
            query: LibraryQuery,
            userId: UserId? = null,
            type: MediaType = MediaType.MOVIE,
        ) = metadataDao.findLibraryTitles(type, libraryId = null, ContentAccess.All, query, userId).map { it.id.value }

        var streamCount = 0

        fun addStream(
            file: MediaLinkId,
            type: StreamEncodingType,
            language: String? = null,
            width: Int? = null,
            height: Int? = null,
            transfer: String? = null,
        ) = db.execute(
            "INSERT INTO stream_encoding " +
                "(id, \"index\", codec_name, type, language, width, height, color_transfer, media_link_id, \"default\") " +
                "VALUES (?, ?, 'x', ?, ?, ?, ?, ?, ?, 1)",
            "stream-${++streamCount}",
            streamCount,
            type.name,
            language,
            width,
            height,
            transfer,
            file.value,
        )

        test("started movies have a position before their end that belongs to the user") {
            val (user, other) = listOf("user", "other").map { library.addUser(it) }
            listOf("begun", "finished", "foreign", "new", "seen").forEach { library.addMovie(it) }
            library.addPosition(user, MetadataId("begun"))
            library.addPosition(user, MetadataId("finished"), position = 99.minutes)
            library.addPosition(other, MetadataId("foreign"))
            watchedDao.markWatched(user, MetadataId("seen"))

            ids(LibraryQuery(isStarted = true), user).shouldContainExactly("begun")
            ids(LibraryQuery(isStarted = false), user).shouldContainExactly("finished", "foreign", "new", "seen")
            ids(LibraryQuery(isStarted = true), other).shouldContainExactly("foreign")
            ids(LibraryQuery(isStarted = true)).size shouldBe 5
        }

        test("started shows have something watched and something left") {
            val user = library.addUser("user")
            listOf("begun", "done", "new", "partly").forEach { library.addShow(it, mapOf(1 to 2)) }
            library.addPosition(user, MetadataId("begun-s1e1"))
            watchedDao.markWatched(user, MetadataId("partly-s1e1"))
            listOf("done-s1e1", "done-s1e2").forEach { watchedDao.markWatched(user, MetadataId(it)) }

            ids(LibraryQuery(isStarted = true), user, MediaType.TV_SHOW).shouldContainExactly("begun", "partly")
            ids(LibraryQuery(isStarted = false), user, MediaType.TV_SHOW).shouldContainExactly("done", "new")
        }

        test("the last watched titles come first and those of others don't count") {
            val (user, other) = listOf("user", "other").map { library.addUser(it) }
            listOf("a", "b", "c", "d").forEach { library.addMovie(it) }
            library.addPosition(user, MetadataId("b"), updatedAt = time(1))
            watchedDao.markWatched(user, MetadataId("c"), time(3))
            library.addPosition(user, MetadataId("d"), updatedAt = time(2))
            watchedDao.markWatched(other, MetadataId("a"), time(9))

            ids(LibraryQuery(LibrarySort.LAST_WATCHED), user).shouldContainExactly("c", "d", "b", "a")
            ids(LibraryQuery(LibrarySort.LAST_WATCHED, descending = false), user).shouldContainExactly("b", "d", "c", "a")

            listOf("x", "y").forEach { library.addShow(it, mapOf(1 to 2)) }
            watchedDao.markWatched(user, MetadataId("x-s1e1"), time(1))
            watchedDao.markWatched(user, MetadataId("y-s1e1"), time(2))
            library.addPosition(user, MetadataId("x-s1e2"), updatedAt = time(3))
            ids(LibraryQuery(LibrarySort.LAST_WATCHED), user, MediaType.TV_SHOW).shouldContainExactly("x", "y")
        }

        test("shows are sorted by the arrival of their newest episode") {
            listOf("a", "b", "c").forEach { library.addShow(it, mapOf(1 to 2)) }
            db.execute("UPDATE media_link SET first_ready_at = NULL")
            mapOf("a-s1e1" to 5, "a-s1e2" to 1, "b-s1e1" to 2, "b-s1e2" to 9).forEach { (episode, readyAt) ->
                db.execute("UPDATE media_link SET first_ready_at = ? WHERE metadata_id = ?", readyAt, episode)
            }
            ids(LibraryQuery(LibrarySort.EPISODE_ADDED), type = MediaType.TV_SHOW).shouldContainExactly("b", "a", "c")
            // Other versions of episodes that are there already.
            val show = MetadataId("a")
            val versions = listOf(
                library.addFile(MetadataId("a-s1e1"), show),
                library.addFile(listOf(MetadataId("a-s1e1"), MetadataId("a-s1e2")), show),
            )
            versions.forEach { db.execute("UPDATE media_link SET first_ready_at = 20 WHERE id = ?", it.value) }
            ids(LibraryQuery(LibrarySort.EPISODE_ADDED), type = MediaType.TV_SHOW).shouldContainExactly("b", "a", "c")
            db.execute("UPDATE media_link SET missing_since = 1 WHERE metadata_id = 'b-s1e2'")
            ids(LibraryQuery(LibrarySort.EPISODE_ADDED), type = MediaType.TV_SHOW).shouldContainExactly("a", "b", "c")
        }

        test("the resolution and HDR have to be in the same file") {
            listOf("both", "one", "sdr", "unknown").forEach { library.addMovie(it, hasFile = false) }

            suspend fun addVideo(
                movie: String,
                height: Int,
                transfer: String?,
            ) = addStream(
                file = library.addFile(MetadataId(movie)),
                type = StreamEncodingType.VIDEO,
                width = height * 16 / 9,
                height = height,
                transfer = transfer,
            )
            addVideo("one", 2160, "smpte2084")
            addVideo("both", 2160, "bt709")
            addVideo("both", 1080, "arib-std-b67")
            addVideo("sdr", 2160, null)

            ids(LibraryQuery(isHdr = true)).shouldContainExactly("both", "one")
            ids(LibraryQuery(isHdr = false)).shouldContainExactly("both", "sdr")
            ids(LibraryQuery(isHdr = true, resolution = VideoResolution.UHD)).shouldContainExactly("one")
        }

        test("an upright video has the resolution of the same picture on its side") {
            val videos = mapOf(
                "upright" to (1080 to 1920),
                "upright-4k" to (2160 to 3840),
                "wide" to (1920 to 800),
                "narrow" to (1440 to 1080),
            )
            videos.forEach { (movie, size) ->
                library.addMovie(movie, hasFile = false)
                addStream(library.addFile(MetadataId(movie)), StreamEncodingType.VIDEO, width = size.first, height = size.second)
            }
            ids(LibraryQuery(resolution = VideoResolution.UHD)).shouldContainExactly("upright-4k")
            ids(LibraryQuery(resolution = VideoResolution.FULL_HD)).shouldContainExactly("narrow", "upright", "wide")
            videos.filterValues { (width, height) -> VideoResolution.of(width, height) == VideoResolution.UHD }.keys shouldBe
                setOf("upright-4k")
            metadataDao
                .findLibraryFilters(MediaType.MOVIE, library.libraryId(MediaKind.MOVIE), ContentAccess.All)
                .resolutions shouldBe listOf(VideoResolution.UHD, VideoResolution.FULL_HD)
        }

        test("an audio language is found by all of its codes in any file") {
            listOf("german", "both", "english").forEach { library.addMovie(it, hasFile = false) }
            val (german, first, second, english) = listOf("german", "both", "both", "english").map { library.addFile(MetadataId(it)) }
            addStream(german, StreamEncodingType.AUDIO, "ger")
            addStream(first, StreamEncodingType.AUDIO, "eng")
            addStream(second, StreamEncodingType.AUDIO, "deu")
            addStream(english, StreamEncodingType.AUDIO, "en")
            addStream(english, StreamEncodingType.SUBTITLE, "deu")
            addStream(english, StreamEncodingType.AUDIO, "und")

            ids(LibraryQuery(audioLanguage = "deu")).shouldContainExactly("both", "german")
            ids(LibraryQuery(audioLanguage = "eng")).shouldContainExactly("both", "english")
            ids(LibraryQuery(audioLanguage = "fra")).shouldBeEmpty()

            metadataDao.findLibraryFilters(MediaType.MOVIE, library.libraryId(MediaKind.MOVIE), ContentAccess.All).run {
                audioLanguages shouldBe listOf("eng", "deu")
                hasHdr shouldBe false
                hasMoreFilters shouldBe true
            }
        }

        test("what the user can't see isn't offered") {
            library.addMovie("adult", hasFile = false, minAge = 18)
            val file = library.addFile(MetadataId("adult"))
            addStream(file, StreamEncodingType.AUDIO, "fra")
            addStream(file, StreamEncodingType.VIDEO, width = 3840, height = 2160, transfer = "smpte2084")
            val movies = library.libraryId(MediaKind.MOVIE)

            metadataDao.findLibraryFilters(MediaType.MOVIE, movies, ContentAccess.All).run {
                audioLanguages shouldBe listOf("fra")
                hasHdr shouldBe true
            }
            metadataDao.findLibraryFilters(MediaType.MOVIE, movies, ContentAccess(setOf(movies), maxAge = 12)).run {
                audioLanguages.shouldBeEmpty()
                hasHdr shouldBe false
            }
        }

        test("letters lead to the first title in both directions") {
            listOf("1917", "\u00c9lite", "Alien", "Aliens", "\u5343\u3068\u5343\u5c0b", "zodiac").forEach { library.addMovie(it) }
            val movies = library.libraryId(MediaKind.MOVIE)

            suspend fun letters(query: LibraryQuery) =
                metadataDao.findLetters(MediaType.MOVIE, movies, ContentAccess.All, query, userId = null).toList()
            letters(LibraryQuery()).shouldContainExactly("#" to 0, "A" to 1, "E" to 3, "Z" to 4)
            letters(LibraryQuery(descending = true)).shouldContainExactly("#" to 0, "Z" to 1, "E" to 2, "A" to 3)
            letters(LibraryQuery(LibrarySort.ADDED)).shouldBeEmpty()
        }
    })
