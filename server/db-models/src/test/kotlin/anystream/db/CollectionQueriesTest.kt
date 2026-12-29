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

import anystream.data.CollectionQueries
import anystream.data.MetadataDbQueries
import anystream.data.UserMediaStateQueries
import anystream.models.AverageRating
import anystream.models.CollectionId
import anystream.models.CollectionType
import anystream.models.ContentAccess
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.models.MediaCollection
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.StreamEncodingType
import anystream.models.VideoResolution
import anystream.models.api.CollectionFilter
import anystream.models.api.CollectionResponse
import anystream.models.api.MovieResponse
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

class CollectionQueriesTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val dao by bindForTest({ CollectionDao(db) })
        val metadataDao by bindForTest({ MetadataDao(db) })
        val watchedDao by bindForTest({ WatchedMediaDao(db) })
        val ratingDao by bindForTest({ UserRatingDao(db) })
        val titleQueries by bindForTest({
            val states = UserMediaStateQueries(db, metadataDao, PlaybackStatesDao(db), watchedDao)
            MetadataDbQueries(db, metadataDao, TagsDao(db), MediaLinkDao(db), PlaybackStatesDao(db), watchedDao, states)
        })
        val queries by bindForTest({
            val states = UserMediaStateQueries(db, metadataDao, PlaybackStatesDao(db), watchedDao)
            CollectionQueries(dao, metadataDao, PlaylistDao(db), titleQueries, states)
        })

        fun ids(vararg ids: String) = ids.map(::MetadataId)

        fun CollectionResponse.titles() = items.map { (it.movie?.id ?: it.tvShow!!.id).value }

        fun List<MediaCollection>.names() = map { it.name }

        /** Movies that a provider keeps together, the first is the oldest. */
        suspend fun addSeries(
            name: String,
            vararg movies: String,
        ): CollectionId {
            val id = CollectionId("id-$name")
            db.execute("INSERT INTO metadata_collection (id, remote_id, name) VALUES (?, ?, ?)", id.value, "wire:collection:$name", name)
            movies.forEachIndexed { index, movie ->
                library.addMovie(movie)
                db.execute(
                    "UPDATE metadata SET remote_id = ?, first_available_at = ? WHERE id = ?",
                    "wire:movie:$movie",
                    "${2000 + index}-01-01T00:00:00Z",
                    movie,
                )
            }
            (movies.toList() + "not-in-the-library").forEach {
                db.execute("INSERT INTO metadata_collection_item (collection_id, remote_id) VALUES (?, ?)", id.value, "wire:movie:$it")
            }
            return id
        }

        suspend fun movies(): LibraryId = library.libraryId(MediaKind.MOVIE)

        test("movies of a series are a collection from the second one on") {
            val user = library.addUser("user")
            val trilogy = addSeries("Trilogy", "b1", "a2", "c3")
            addSeries("Alone", "alone")
            val all = queries.findAll(user, ContentAccess.All, canEdit = true, movies())
            all shouldBe listOf(MediaCollection(trilogy, "Trilogy", CollectionType.AUTOMATIC, size = 3, posterIds = ids("b1", "a2", "c3")))
            queries.findAll(user, ContentAccess.All, canEdit = true, library.libraryId(MediaKind.TV)).shouldBeEmpty()
            queries.find(trilogy, user, ContentAccess.All, canEdit = false).shouldNotBeNull().titles() shouldBe listOf("b1", "a2", "c3")

            db.execute("UPDATE media_link SET missing_since = 1 WHERE metadata_id IN ('a2', 'c3')")
            queries.findAll(user, ContentAccess.All, canEdit = true, movies()).shouldBeEmpty()
            titleQueries.findMovieById(MetadataId("b1"), ContentAccess.All)!!.collections shouldBe emptyList()
        }

        test("a collection that isn't in one library is counted as a whole") {
            val user = library.addUser("user")
            addSeries("Series", "one", "two", "three")
            val other = library.addDirectory(MediaKind.MOVIE)
            db.execute("UPDATE media_link SET directory_id = ? WHERE metadata_id = 'three'", other.id.value)
            queries.findAll(user, ContentAccess.All, canEdit = false, movies()).single().size shouldBe 3
            queries.findAll(user, ContentAccess.All, canEdit = false, other.libraryId).shouldBeEmpty()

            // Nobody knows what is in this file.
            db.execute("UPDATE media_link SET metadata_id = NULL WHERE id = ?", library.addFile(MetadataId("one")).value)
            dao.add(dao.create("Own", null, filter = null), MetadataId("three"))
            queries.findAll(user, ContentAccess.All, canEdit = false, movies()).names() shouldBe listOf("Series")
        }

        test("a movie with nothing but extras isn't in a collection") {
            val user = library.addUser("user")
            addSeries("Series", "a", "b")
            val own = dao.create("Own", null, filter = null)
            listOf("a", "b").forEach { dao.add(own, MetadataId(it)) }
            library.addExtra(MetadataId("b"))
            queries.findAll(user, ContentAccess.All, canEdit = false, movies()).names() shouldBe listOf("Own", "Series")

            db.execute("DELETE FROM media_link WHERE metadata_id = 'b'")
            queries.findAll(user, ContentAccess.All, canEdit = false, movies()).names() shouldBe listOf("Own")
            queries.find(own, user, ContentAccess.All, canEdit = false)!!.titles() shouldBe listOf("a")
        }

        test("people put movies and shows in an order of their own") {
            val user = library.addUser("user")
            listOf("a", "b", "c").forEach { library.addMovie(it) }
            library.addShow("show", mapOf(0 to 1, 1 to 2))
            val id = dao.create("Weekend", "What we like", filter = null)
            listOf("a", "show", "b", "a").forEach { dao.add(id, MetadataId(it)) shouldBe true }
            listOf("show-s1", "show-s1e1", "unknown").forEach { dao.add(id, MetadataId(it)) shouldBe false }
            dao.add(CollectionId("unknown"), MetadataId("a")) shouldBe false

            suspend fun read() = queries.find(id, user, ContentAccess.All, canEdit = false).shouldNotBeNull()
            read().run {
                titles() shouldBe listOf("a", "show", "b")
                collection.description shouldBe "What we like"
                items.map { it.mediaLinkId != null } shouldBe listOf(true, false, true)
                userStates.keys shouldBe ids("a", "show", "b").toSet()
            }
            dao.move(id, MetadataId("b"), before = MetadataId("a")) shouldBe true
            dao.move(id, MetadataId("a"), before = null) shouldBe true
            dao.move(id, MetadataId("a"), before = MetadataId("a")) shouldBe true
            dao.move(id, MetadataId("a"), before = MetadataId("c")) shouldBe false
            dao.move(id, MetadataId("c"), before = null) shouldBe false
            read().titles() shouldBe listOf("b", "show", "a")
            queries.find(id, user, ContentAccess.All, canEdit = false, offset = 1, limit = 1)!!.run { titles() to total } shouldBe
                (listOf("show") to 3)

            // Specials aren't part of the story.
            queries.findPlaylist(id, user, ContentAccess.All)!!.items.map { it.metadataId.value } shouldBe
                listOf("b", "show-s1e1", "show-s1e2", "a")

            listOf(MediaKind.MOVIE, MediaKind.TV).forEach {
                queries.findAll(user, ContentAccess.All, canEdit = false, library.libraryId(it)).names() shouldBe listOf("Weekend")
            }
            titleQueries.findShowById(MetadataId("show"), ContentAccess.All)!!.collections!!.names() shouldBe listOf("Weekend")
            dao.remove(id, MetadataId("show")) shouldBe true
            dao.remove(id, MetadataId("show")) shouldBe false
            dao.change(id, "Renamed", description = null) shouldBe true
            read().collection.run { name to description } shouldBe ("Renamed" to null)
            dao.delete(id) shouldBe true
            dao.delete(id) shouldBe false
            queries.find(id, user, ContentAccess.All, canEdit = true).shouldBeNull()
        }

        test("empty collections are only for those who can fill them") {
            val user = library.addUser("user")
            library.addMovie("movie")
            val id = dao.create("Empty", null, filter = null)
            queries.findAll(user, ContentAccess.All, canEdit = true, movies()).names() shouldBe listOf("Empty")
            queries.findAll(user, ContentAccess.All, canEdit = false, movies()).shouldBeEmpty()
            queries.find(id, user, ContentAccess.All, canEdit = false).shouldBeNull()
            queries.find(id, user, ContentAccess.All, canEdit = true).shouldNotBeNull().total shouldBe 0
        }

        test("limited users only see their part, and nothing of what has none") {
            val user = library.addUser("user")
            library.addMovie("child", minAge = 6)
            library.addMovie("adult", minAge = 18)
            val mixed = dao.create("Mixed", null, filter = null)
            val adult = dao.create("Adult", null, filter = null)
            listOf("adult", "child").forEach { dao.add(mixed, MetadataId(it)) }
            dao.add(adult, MetadataId("adult"))
            val smart = dao.create("Smart", null, CollectionFilter(movies(), LibraryQuery()))
            val otherLibrary = library.addDirectory(MediaKind.MOVIE).libraryId
            val hidden = dao.create("Hidden", null, CollectionFilter(otherLibrary, LibraryQuery()))

            val limits = ContentAccess(setOf(movies()), maxAge = 12)
            queries.findAll(user, limits, canEdit = false).names() shouldBe listOf("Mixed", "Smart")
            listOf(mixed, smart).forEach {
                queries.find(it, user, limits, canEdit = false)!!.run { titles() to total } shouldBe (listOf("child") to 1)
                queries.findPlaylist(it, user, limits)!!.items.map { item -> item.metadataId } shouldBe ids("child")
            }
            listOf(adult, hidden).forEach {
                queries.find(it, user, limits, canEdit = false).shouldBeNull()
                queries.findPlaylist(it, user, limits).shouldBeNull()
            }
            queries.search(listOf("mix"), user, limits, limit = 5).single().posterIds shouldBe ids("child")
            queries.search(listOf("adult"), user, limits, limit = 5).shouldBeEmpty()
        }

        test("a smart collection shows what fits now and stays when everything was watched") {
            val user = library.addUser("user")
            listOf("b", "a").forEach { library.addMovie(it) }
            val filter = CollectionFilter(movies(), LibraryQuery(LibrarySort.TITLE, descending = true, watched = false, addedWithin = 30))
            val id = dao.create("New for me", null, filter)

            suspend fun read() = queries.find(id, user, ContentAccess.All, canEdit = false)!!.titles()
            read() shouldBe listOf("b", "a")
            dao.add(id, MetadataId("a")) shouldBe false
            db.execute("UPDATE metadata SET created_at = ? WHERE id = 'b'", (Clock.System.now() - 31.days).toString())
            read() shouldBe listOf("a")
            watchedDao.markWatched(user, MetadataId("a"))
            read().shouldBeEmpty()
            library.addMovie("c")
            read() shouldBe listOf("c")
            watchedDao.markWatched(user, MetadataId("c"))
            queries.findAll(user, ContentAccess.All, canEdit = false).names() shouldBe listOf("New for me")

            val removed = LibraryDao(db).insertLibrary(MediaKind.MOVIE).id
            val gone = dao.create("Gone", null, CollectionFilter(removed, LibraryQuery()))
            db.execute("DELETE FROM library WHERE id = ?", removed.value)
            queries.find(gone, user, ContentAccess.All, canEdit = true).shouldBeNull()
        }

        test("the resolution is the one of any file that the user can see") {
            suspend fun addVideo(
                file: MediaLinkId,
                width: Int,
                height: Int,
            ) = db.execute(
                "INSERT INTO stream_encoding " +
                    "(id, \"index\", codec_name, codec_long_name, type, width, height, media_link_id, \"default\") " +
                    "VALUES (?, 0, 'hevc', '', ?, ?, ?, ?, 1)",
                "s-$file",
                StreamEncodingType.VIDEO.name,
                width,
                height,
                file.value,
            )
            library.addMovie("both", hasFile = false)
            library.addMovie("wide", hasFile = false)
            library.addMovie("unknown")
            library.addShow("show", emptyMap())
            addVideo(library.addFile(MetadataId("both")), 3840, 1600)
            addVideo(library.addFile(MetadataId("both")), 720, 576)
            addVideo(library.addFile(MetadataId("wide")), 1920, 800)
            addVideo(library.addExtra(MetadataId("wide")), 1280, 720)
            val tvDirectory = library.addDirectory(MediaKind.TV)
            addVideo(library.addFile(MetadataId("show"), MetadataId("show"), directory = tvDirectory), 1280, 720)

            suspend fun find(resolution: VideoResolution) =
                metadataDao
                    .findLibraryTitles(MediaType.MOVIE, movies(), ContentAccess.All, LibraryQuery(resolution = resolution))
                    .map { it.id.value }
            find(VideoResolution.UHD) shouldBe listOf("both")
            find(VideoResolution.FULL_HD) shouldBe listOf("wide")
            find(VideoResolution.HD).shouldBeEmpty()
            find(VideoResolution.SD) shouldBe listOf("both")
            metadataDao.findLibraryFilters(MediaType.MOVIE, movies(), ContentAccess.All).run {
                resolutions shouldBe listOf(VideoResolution.UHD, VideoResolution.FULL_HD, VideoResolution.SD)
                addedWithin shouldBe listOf(7, 30, 90, 365)
            }
            val inHd = LibraryQuery(resolution = VideoResolution.HD)
            metadataDao.findLibraryTitles(MediaType.TV_SHOW, tvDirectory.libraryId, ContentAccess.All, inHd).size shouldBe 1
        }

        test("names are found by parts of their words") {
            val user = library.addUser("user")
            addSeries("The Lord of the Rings Collection", "one", "two")
            addSeries("100% Wolf", "three", "four")

            suspend fun search(vararg words: String) = queries.search(words.toList(), user, ContentAccess.All, limit = 5).names()
            search("ring", "LORD") shouldBe listOf("The Lord of the Rings Collection")
            search("ring", "wolf").shouldBeEmpty()
            search("%") shouldBe listOf("100% Wolf")
            search().shouldBeEmpty()
        }

        test("the average counts every user until they are deleted") {
            val film = library.addMovie("film")
            val user = library.addUser("user")
            val other = library.addUser("other")
            ratingDao.findAverage(film) shouldBe null
            ratingDao.set(user, film, 10, ContentAccess.All)
            ratingDao.set(other, film, 7, ContentAccess.All)
            ratingDao.findAverage(film) shouldBe AverageRating(8.5, 2)
            ratingDao.set(other, film, 6, ContentAccess.All)
            ratingDao.findAverage(film) shouldBe AverageRating(8.0, 2)
            db.execute("DELETE FROM user WHERE id = ?", other.value)
            ratingDao.findAverage(film) shouldBe AverageRating(10.0, 1)
        }

        test("ratings belong to one user and sort their library") {
            val (user, other) = listOf("user", "other").map { library.addUser(it) }
            listOf("a", "b", "c").forEach { library.addMovie(it, minAge = 12) }
            library.addShow("show", mapOf(1 to 1))
            ratingDao.set(user, MetadataId("c"), 3, ContentAccess.All) shouldBe true
            ratingDao.set(user, MetadataId("b"), 10, ContentAccess.All) shouldBe true
            ratingDao.set(user, MetadataId("b"), 9, ContentAccess.All) shouldBe true
            ratingDao.set(other, MetadataId("a"), 5, ContentAccess.All) shouldBe true
            ratingDao.set(user, MetadataId("show"), 7, ContentAccess.All) shouldBe true
            ratingDao.set(user, MetadataId("show-s1e1"), 7, ContentAccess.All) shouldBe false
            ratingDao.set(user, MetadataId("a"), 7, ContentAccess(maxAge = 6)) shouldBe false

            suspend fun sorted(descending: Boolean?) =
                metadataDao
                    .findLibraryTitles(MediaType.MOVIE, movies(), ContentAccess.All, LibraryQuery(LibrarySort.MY_RATING, descending), user)
                    .map { it.id.value }
            sorted(descending = null).shouldContainExactly("b", "c", "a")
            sorted(descending = false).shouldContainExactly("c", "b", "a")

            suspend fun read() =
                (titleQueries.findMediaById(MetadataId("b"), ContentAccess.All, includePlaybackStateForUser = user) as MovieResponse)
                    .personalRating
                    ?.value
            read() shouldBe 9
            ratingDao.set(user, MetadataId("b"), null, ContentAccess.All) shouldBe true
            read().shouldBeNull()
        }
    })
