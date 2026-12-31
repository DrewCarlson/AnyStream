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
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.TAG
import anystream.models.ContentAccess
import anystream.models.CreditJob
import anystream.models.CreditType
import anystream.models.Descriptor
import anystream.models.DirectoryId
import anystream.models.Library
import anystream.models.LibraryFilters
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkType
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataCredit
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.Person
import anystream.models.TagId
import anystream.models.TagType
import anystream.models.TvShow
import anystream.util.ObjectId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class LibraryBrowsingTest :
    FunSpec({
        val db by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val metadataDao by bindForTest({ MetadataDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val tagsDao by bindForTest({ TagsDao(db) })
        val watchedMediaDao by bindForTest({ WatchedMediaDao(db) })
        val searchDao by bindForTest({ SearchableContentDao(db) })
        val queries by bindForTest({
            val playbackStatesDao = PlaybackStatesDao(db)
            val userStates = UserMediaStateQueries(db, metadataDao, playbackStatesDao, watchedMediaDao)
            MetadataDbQueries(db, metadataDao, tagsDao, mediaLinkDao, playbackStatesDao, watchedMediaDao, userStates)
        })

        suspend fun addLibrary(
            kind: MediaKind,
            path: String,
        ): Pair<Library, DirectoryId> {
            val library = libraryDao.insertLibrary(kind, name = path)
            val root = libraryDao.insertDirectory(null, library.id, path)
            return library to libraryDao.insertDirectory(root.id, library.id, "$path/nested").id
        }

        suspend fun addFile(
            title: Metadata,
            directoryId: DirectoryId,
            descriptor: Descriptor = Descriptor.VIDEO,
        ) {
            val id = MediaLinkId(ObjectId.next())
            mediaLinkDao.insertLink(
                MediaLink(
                    id = id,
                    directoryId = directoryId,
                    filePath = "/files/${id.value}",
                    descriptor = descriptor,
                    mediaKind = title.mediaKind,
                    type = MediaLinkType.LOCAL,
                    createdAt = Instant.fromEpochSeconds(0),
                    updatedAt = Instant.fromEpochSeconds(0),
                    metadataId = title.id,
                    rootMetadataId = title.rootId ?: title.id,
                ),
            )
        }

        suspend fun addTitle(
            id: String,
            title: String = id,
            type: MediaType = MediaType.MOVIE,
            directoryId: DirectoryId? = null,
            released: String? = null,
            added: Int = 0,
            runtime: Duration? = 90.minutes,
            rating: Int? = null,
            contentRating: String? = null,
        ): Metadata {
            val metadata = Metadata(
                id = MetadataId(id),
                title = title,
                firstAvailableAt = released?.let { Instant.parse("${it}T00:00:00Z") },
                createdAt = Instant.fromEpochSeconds(added.toLong()),
                updatedAt = Instant.fromEpochSeconds(added.toLong()),
                runtime = runtime.takeIf { type == MediaType.MOVIE },
                tmdbRating = rating,
                contentRating = contentRating,
                mediaKind = if (type == MediaType.MOVIE) MediaKind.MOVIE else MediaKind.TV,
                mediaType = type,
            )
            metadataDao.insertMetadata(metadata)
            if (directoryId != null) addFile(metadata, directoryId)
            return metadata
        }

        suspend fun addEpisode(
            show: Metadata,
            season: Int,
            number: Int,
            directoryId: DirectoryId? = null,
        ): MetadataId {
            val episode = Metadata(
                id = MetadataId("${show.id.value}-$season-$number"),
                rootId = show.id,
                parentId = MetadataId("${show.id.value}-$season"),
                parentIndex = season,
                index = number,
                title = "Episode $number",
                createdAt = Instant.fromEpochSeconds(0),
                updatedAt = Instant.fromEpochSeconds(0),
                mediaKind = MediaKind.TV,
                mediaType = MediaType.TV_EPISODE,
            )
            metadataDao.insertMetadata(episode)
            if (directoryId != null) addFile(episode, directoryId)
            return episode.id
        }

        suspend fun addGenre(
            name: String,
            vararg titles: Metadata,
        ): TagId {
            val id = tagsDao.insertTag(name, TagType.GENRE, null)
            titles.forEach { tagsDao.insertMetadataGenreLink(it.id, id) }
            return id
        }

        suspend fun movieIds(
            query: LibraryQuery = LibraryQuery(),
            libraryId: LibraryId? = null,
        ) = queries.findMovies(access = ContentAccess.All, query = query, libraryId = libraryId).movies.map { it.id.value }

        test("titles are sorted without regard to case and accents, equal ones by year") {
            addTitle("remake", "solaris", released = "2002-11-27")
            addTitle("original", "Solaris", released = "1972-03-20")
            addTitle("elite", "\u00c9lite")
            addTitle("zodiac", "Zodiac")
            addTitle("apple", "apple")

            movieIds().shouldContainExactly("apple", "elite", "original", "remake", "zodiac")
            movieIds(LibraryQuery(descending = true)).shouldContainExactly("zodiac", "original", "remake", "elite", "apple")
        }

        test("a sort title takes the place of the title") {
            addTitle("matrix", "The Matrix")
            addTitle("alien", "Alien")
            addTitle("zodiac", "Zodiac")
            db.execute("UPDATE metadata SET sort_title = 'Matrix 1' WHERE id = 'matrix'")
            db.execute("UPDATE metadata SET sort_title = '\u00c1a' WHERE id = 'zodiac'")
            movieIds().shouldContainExactly("zodiac", "alien", "matrix")
        }

        test("every sort starts with the highest and leaves titles without a value for last") {
            addTitle("a", released = "1999-01-01", added = 3, runtime = 2.hours, rating = 70)
            addTitle("b", released = "2010-01-01", added = 1, runtime = 100.minutes, rating = 85)
            addTitle("c", released = "1980-01-01", added = 2, runtime = 45.minutes, rating = 9)
            addTitle("d", added = 0, runtime = Duration.ZERO, rating = 0)

            movieIds(LibraryQuery(LibrarySort.RELEASED)).shouldContainExactly("b", "a", "c", "d")
            movieIds(LibraryQuery(LibrarySort.RELEASED, descending = false)).shouldContainExactly("c", "a", "b", "d")
            movieIds(LibraryQuery(LibrarySort.ADDED)).shouldContainExactly("a", "c", "b", "d")
            movieIds(LibraryQuery(LibrarySort.RUNTIME)).shouldContainExactly("a", "b", "c", "d")
            movieIds(LibraryQuery(LibrarySort.RUNTIME, descending = false)).shouldContainExactly("c", "b", "a", "d")
            movieIds(LibraryQuery(LibrarySort.RATING)).shouldContainExactly("b", "a", "c", "d")
        }

        test("pages don't overlap and count all titles that match") {
            val movies = (1..7).map { addTitle("m$it", "Same title", contentRating = if (it == 4) "R" else "PG") }
            addGenre("Drama", *movies.drop(1).toTypedArray())
            val query = LibraryQuery(contentRating = "PG")

            val pages = listOf(0, 2, 4, 6).map { queries.findMovies(access = ContentAccess.All, limit = 2, offset = it, query = query) }
            pages.map { it.total }.distinct() shouldBe listOf(6)
            pages.flatMap { page -> page.movies.map { it.id.value } } shouldBe listOf("m1", "m2", "m3", "m5", "m6", "m7")
            queries.findMovies(access = ContentAccess.All, limit = 2, offset = 100).run { this.movies.size to total } shouldBe (0 to 7)
        }

        test("filters are combined") {
            val old = addTitle("old", released = "1999-12-31", contentRating = "R")
            val new = addTitle("new", released = "2000-01-01", contentRating = "R")
            addTitle("child", released = "2009-12-31", contentRating = "G")
            addTitle("unknown")
            val drama = addGenre("Drama", old, new)

            movieIds(LibraryQuery(decade = 2000)).shouldContainExactly("child", "new")
            movieIds(LibraryQuery(genre = drama)).shouldContainExactly("new", "old")
            movieIds(LibraryQuery(genre = drama, decade = 1990, contentRating = "R")).shouldContainExactly("old")
            movieIds(LibraryQuery(genre = TagId("unknown"))).shouldBeEmpty()
            movieIds(LibraryQuery(decade = Int.MAX_VALUE)).shouldBeEmpty()
        }

        test("watched movies are those of the user") {
            val (user, other) = listOf(0, 1).map(::createUserObject).onEach { UserDao(db).insertUser(it, emptySet()) }
            addTitle("seen")
            addTitle("unseen")
            watchedMediaDao.markWatched(user.id, MetadataId("seen"))
            watchedMediaDao.markWatched(other.id, MetadataId("unseen"))

            suspend fun ids(watched: Boolean) =
                queries
                    .findMovies(
                        access = ContentAccess.All,
                        query = LibraryQuery(watched = watched),
                        userId = user.id,
                    ).movies
                    .map { it.id.value }
            ids(true).shouldContainExactly("seen")
            ids(false).shouldContainExactly("unseen")
        }

        test("a show is watched when no regular episode with a file is left") {
            val user = createUserObject().also { UserDao(db).insertUser(it, emptySet()) }
            val (_, directory) = addLibrary(MediaKind.TV, "/tv")
            val done = addTitle("done", type = MediaType.TV_SHOW)
            watchedMediaDao.markWatched(user.id, addEpisode(done, 1, 1, directory))
            addEpisode(done, 1, 2)
            addEpisode(done, 0, 1, directory)
            val started = addTitle("started", type = MediaType.TV_SHOW)
            watchedMediaDao.markWatched(user.id, addEpisode(started, 1, 1, directory))
            addEpisode(started, 1, 2, directory)
            addEpisode(addTitle("specials", type = MediaType.TV_SHOW), 0, 1, directory)

            suspend fun ids(watched: Boolean) =
                queries
                    .findShows(
                        access = ContentAccess.All,
                        query = LibraryQuery(watched = watched),
                        userId = user.id,
                    ).tvShows
                    .map { it.id.value }
            ids(true).shouldContainExactly("done")
            ids(false).shouldContainExactly("specials", "started")
        }

        test("shows are filtered and paged") {
            listOf("c", "a", "b").forEach { addTitle(it, type = MediaType.TV_SHOW, released = "2015-01-01") }
            addTitle("d", type = MediaType.TV_SHOW, released = "2001-01-01")

            val page = queries.findShows(
                access = ContentAccess.All,
                limit = 2,
                offset = 1,
                query = LibraryQuery(LibrarySort.RUNTIME, decade = 2010),
            )
            page.tvShows.map(TvShow::name).shouldContainExactly("b", "c")
            page.total shouldBe 3
        }

        test("each library only has the titles with a file in it") {
            val (movies, movieDirectory) = addLibrary(MediaKind.MOVIE, "/movies")
            val (kids, kidsDirectory) = addLibrary(MediaKind.MOVIE, "/kids")
            val (tv, tvDirectory) = addLibrary(MediaKind.TV, "/tv")
            val (anime, _) = addLibrary(MediaKind.TV, "/anime")
            addTitle("adult", directoryId = movieDirectory, released = "1995-01-01", contentRating = "R")
            val child = addTitle("child", directoryId = kidsDirectory, released = "2015-01-01", contentRating = "G")
            addFile(addTitle("both", directoryId = movieDirectory), kidsDirectory)
            addTitle("gone")
            addFile(addTitle("subtitles"), movieDirectory, Descriptor.SUBTITLE)
            addEpisode(addTitle("show", type = MediaType.TV_SHOW), 1, 1, tvDirectory)
            val family = addGenre("Family", child)

            movieIds(libraryId = movies.id).shouldContainExactly("adult", "both")
            movieIds(libraryId = kids.id).shouldContainExactly("both", "child")
            queries.findMovies(access = ContentAccess.All, libraryId = kids.id, limit = 1).total shouldBe 2
            queries
                .findShows(access = ContentAccess.All, libraryId = tv.id)
                .tvShows
                .map(TvShow::name)
                .shouldContainExactly("show")
            queries.findShows(access = ContentAccess.All, libraryId = anime.id).tvShows.shouldBeEmpty()

            metadataDao.findLibraryFilters(MediaType.MOVIE, movies.id, ContentAccess.All) shouldBe
                LibraryFilters(decades = listOf(1990), contentRatings = listOf("R"), hasCollections = true, hasMoreFilters = true)
            metadataDao.findLibraryFilters(MediaType.MOVIE, kids.id, ContentAccess.All).run {
                genres.map { it.id } shouldBe listOf(family)
                decades shouldBe listOf(2010)
                contentRatings shouldBe listOf("G")
            }
        }

        fun cast(
            person: TagId,
            title: MetadataId,
            character: String,
        ) = MetadataCredit(person, title, CreditType.CAST, character, order = 0, job = null)

        test("a person has the titles of the library with everything they did, newest first") {
            val (_, movies) = addLibrary(MediaKind.MOVIE, "/movies")
            val (_, tv) = addLibrary(MediaKind.TV, "/tv")
            val old = addTitle("old", directoryId = movies, released = "1990-01-01")
            val new = addTitle("new", directoryId = movies, released = "2020-01-01")
            val gone = addTitle("gone")
            val show = addTitle("show", type = MediaType.TV_SHOW)
            val episode = addEpisode(show, 1, 1, tv)
            val person = tagsDao.insertTag("Some One", TagType.PERSON, 5)
            tagsDao.insertCredits(
                listOf(
                    cast(person, old.id, "Hero"),
                    cast(person, old.id, "Twin"),
                    cast(person, new.id, ""),
                    cast(person, gone.id, "Ghost"),
                    cast(person, episode, "Guest"),
                    MetadataCredit(person, new.id, CreditType.CREW, null, null, CreditJob.DIRECTOR),
                    MetadataCredit(person, new.id, CreditType.CREW, null, null, CreditJob.WRITER),
                ),
            )

            val user = createUserObject().also { UserDao(db).insertUser(it, emptySet()) }.id
            watchedMediaDao.markWatched(user, old.id)
            val response = queries.findPerson(person, ContentAccess.All, user).shouldNotBeNull()
            response.userStates.mapValues { it.value.isWatched } shouldBe mapOf(new.id to false, old.id to true, show.id to false)
            response.person shouldBe Person(person, "Some One", 5, hasPicture = false)
            response.movies.map(Movie::id).shouldContainExactly(new.id, old.id)
            response.tvShows.map(TvShow::id).shouldContainExactly(show.id)
            response.characters shouldBe mapOf(old.id to listOf("Hero", "Twin"), show.id to listOf("Guest"))
            response.jobs.keys shouldBe setOf(new.id)
            response.jobs.getValue(new.id).shouldContainExactlyInAnyOrder(CreditJob.DIRECTOR, CreditJob.WRITER)
        }

        test("only people are people") {
            queries.findPerson(TagId("unknown"), ContentAccess.All).shouldBeNull()
            queries.findPerson(addGenre("Drama"), ContentAccess.All).shouldBeNull()
        }

        test("people of the library are found by the start of their names") {
            val (_, movies) = addLibrary(MediaKind.MOVIE, "/movies")
            val titles = (1..2).map { addTitle("m$it", directoryId = movies) }
            val gone = addTitle("gone")
            val rare = tagsDao.insertTag("Pen\u00e9lope Aaa", TagType.PERSON, 1)
            val frequent = tagsDao.insertTag("Penelope Zzz", TagType.PERSON, 2)
            val absent = tagsDao.insertTag("Penelope Absent", TagType.PERSON, 3)
            tagsDao.insertTag("Penelope Genre", TagType.GENRE, 4)
            tagsDao.insertCredits(
                titles.map { cast(frequent, it.id, "x") } + cast(rare, titles[0].id, "y") + cast(absent, gone.id, "z"),
            )

            searchDao.searchPeople("\"pene\"*", limit = 10, access = ContentAccess.All).map(Person::id).shouldContainExactly(frequent, rare)
            searchDao.searchPeople("\"pene\"*", limit = 1, access = ContentAccess.All).map(Person::id).shouldContainExactly(frequent)

            db
                .update(TAG)
                .set(TAG.NAME, "Renamed")
                .where(TAG.ID.eq(rare))
                .execute()
            searchDao.searchPeople("\"renamed\"*", limit = 10, access = ContentAccess.All).map(Person::name).shouldContainExactly("Renamed")
            db.deleteFrom(TAG).where(TAG.ID.eq(frequent)).execute()
            searchDao.searchPeople("\"pene\"*", limit = 10, access = ContentAccess.All).shouldBeEmpty()
        }

        test("a large library is read with a page of any size") {
            val titles = (1..33_000).map { index ->
                Metadata(
                    id = MetadataId("m$index"),
                    title = "Movie $index",
                    createdAt = Instant.fromEpochSeconds(0),
                    updatedAt = Instant.fromEpochSeconds(0),
                    runtime = 90.minutes,
                    mediaKind = MediaKind.MOVIE,
                    mediaType = MediaType.MOVIE,
                )
            }
            metadataDao.insertMetadata(titles)
            db.fetchCount(METADATA) shouldBe titles.size

            val user = createUserObject().also { UserDao(db).insertUser(it, emptySet()) }.id
            val response = queries.findMovies(access = ContentAccess.All, includeLinks = true, userId = user)
            response.movies.size shouldBe titles.size
            response.userStates.size shouldBe titles.size
        }
    })
