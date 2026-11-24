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
import anystream.db.tables.references.DIRECTORY
import anystream.db.tables.references.LIBRARY
import anystream.models.ContentAccess
import anystream.models.CreditType
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaType
import anystream.models.MetadataCredit
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.PERMISSIONS_TO_SEE_EVERYTHING
import anystream.models.Permission
import anystream.models.TagType
import anystream.models.TvShow
import anystream.models.UserId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlin.time.Duration.Companion.minutes

class ContentAccessTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val accessDao by bindForTest({ UserAccessDao(db) })
        val userDao by bindForTest({ UserDao(db) })
        val metadataDao by bindForTest({ MetadataDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val tagsDao by bindForTest({ TagsDao(db) })
        val playbackStatesDao by bindForTest({ PlaybackStatesDao(db) })
        val watchedMediaDao by bindForTest({ WatchedMediaDao(db) })
        val states by bindForTest({ UserMediaStateQueries(db, metadataDao, playbackStatesDao, watchedMediaDao) })
        val queries by bindForTest({
            MetadataDbQueries(db, metadataDao, tagsDao, mediaLinkDao, playbackStatesDao, watchedMediaDao, states)
        })
        val watching by bindForTest({ WatchingQueries(db, metadataDao, mediaLinkDao, playbackStatesDao) })

        val upTo12 = ContentAccess(maxAge = 12)

        test("the limits of a user are replaced as a whole, and don't apply to administrators") {
            val user = library.addUser("user")
            val movies = library.libraryId(MediaKind.MOVIE)
            accessDao.fetchLimits(user) shouldBe ContentAccess.All

            val limits = ContentAccess(setOf(movies, LibraryId("deleted")), maxAge = 12, allowsUnrated = true)
            accessDao.save(user, limits) shouldBe true
            accessDao.fetchLimits() shouldBe mapOf(user to limits.copy(libraryIds = setOf(movies)))
            accessDao.findAccess(user, setOf(Permission.ViewCollection, Permission.ManageTorrents)).isLimited shouldBe true
            listOf(Permission.Global, Permission.ManageCollection, Permission.ConfigureSystem).forEach {
                accessDao.findAccess(user, setOf(it)) shouldBe ContentAccess.All
            }

            // Nothing is left to see, instead of everything.
            db.deleteFrom(DIRECTORY).where(DIRECTORY.LIBRARY_ID.eq(movies)).awaitFirstOrNull()
            db.deleteFrom(LIBRARY).where(LIBRARY.ID.eq(movies)).awaitFirstOrNull()
            accessDao.fetchLimits(user).libraryIds shouldBe emptySet()

            accessDao.save(user, ContentAccess.All) shouldBe true
            accessDao.fetchLimits().keys.shouldBeEmpty()
            accessDao.save(UserId("unknown"), limits) shouldBe false
        }

        test("everyone can see what no limit that takes effect hides") {
            val movies = library.libraryId(MediaKind.MOVIE)
            val shows = library.libraryId(MediaKind.TV)
            val (first, second, third, other) = listOf("first", "second", "third", "other").map { library.addUser(it) }

            accessDao.save(other, ContentAccess(emptySet(), maxAge = 0))
            PERMISSIONS_TO_SEE_EVERYTHING.forEach {
                userDao.replacePermissions(other, setOf(Permission.ViewCollection, it))
                accessDao.findCommonAccess() shouldBe ContentAccess.All
            }
            userDao.replacePermissions(other, setOf(Permission.ViewCollection))
            accessDao.findCommonAccess() shouldBe ContentAccess(emptySet(), maxAge = 0)
            userDao.updateDisabled(other, isDisabled = true, isOidcEnabled = false)
            accessDao.findCommonAccess() shouldBe ContentAccess.All

            accessDao.save(first, ContentAccess(setOf(movies, shows)))
            accessDao.findCommonAccess() shouldBe ContentAccess(setOf(movies, shows))
            accessDao.save(second, ContentAccess(setOf(movies), maxAge = 16, allowsUnrated = true))
            accessDao.findCommonAccess() shouldBe ContentAccess(setOf(movies), maxAge = 16, allowsUnrated = true)
            accessDao.save(third, ContentAccess(maxAge = 12))
            accessDao.findCommonAccess() shouldBe ContentAccess(setOf(movies), maxAge = 12)
        }

        test("titles for older people and without a rating are hidden") {
            library.addMovie("kids", minAge = 6)
            library.addMovie("limit", minAge = 12)
            library.addMovie("adults", minAge = 18)
            library.addMovie("unrated")

            suspend fun visible(access: ContentAccess) = queries.findMovies(access).movies.map { it.id.value }
            visible(upTo12).shouldContainExactlyInAnyOrder("kids", "limit")
            visible(upTo12.copy(allowsUnrated = true)).shouldContainExactlyInAnyOrder("kids", "limit", "unrated")
            visible(ContentAccess(maxAge = 0)).shouldBeEmpty()
            visible(ContentAccess.All).size shouldBe 4

            queries.findRecentlyAddedMovies(1, upTo12).size shouldBe 1
            queries
                .findRecentlyAddedMovies(10, upTo12)
                .keys
                .map { it.id.value }
                .shouldContainExactlyInAnyOrder("kids", "limit")
            queries.findMediaById(MetadataId("adults"), upTo12).shouldBeNull()
            queries.findMediaById(MetadataId("unrated"), upTo12).shouldBeNull()
            queries.findMediaById(MetadataId("kids"), upTo12).shouldNotBeNull()
        }

        test("a title in several libraries only has the files of the allowed ones") {
            val movie = library.addMovie("movie")
            val file = mediaLinkDao.findByMetadataId(movie, ContentAccess.All).single().id
            val other = library.addDirectory(MediaKind.MOVIE)
            val otherFile = library.addFile(movie, directory = other)
            val hidden = library.addMovie("hidden", hasFile = false)
            library.addFile(hidden, directory = other)
            val user = library.addUser("user")
            library.addPosition(user, movie)
            val access = ContentAccess(setOf(library.libraryId(MediaKind.MOVIE)))

            val response = queries.findMovieById(movie, access, includeLinks = true).shouldNotBeNull()
            response.mediaLinks.map(MediaLink::id).shouldContainExactly(file)
            queries
                .findMovieById(movie, ContentAccess.All, includeLinks = true)
                .shouldNotBeNull()
                .mediaLinks.size shouldBe 2
            queries.findMovies(access, includeLinks = true).run {
                movies.map(Movie::id).shouldContainExactly(movie)
                mediaLinks.values.map(MediaLink::id).shouldContainExactly(file)
            }
            mediaLinkDao.findById(otherFile, access).shouldBeNull()
            mediaLinkDao.findById(file, access).shouldNotBeNull()

            val onlyOther = ContentAccess(setOf(checkNotNull(other.libraryId)))
            playbackStatesDao.findByUserIdAndMetadataId(user, movie, access).shouldNotBeNull().mediaLinkId shouldBe file
            playbackStatesDao.findByUserIdAndMetadataId(user, movie, onlyOther).shouldBeNull()
            queries.findMovieById(movie, ContentAccess(emptySet())).shouldBeNull()
        }

        test("a title stays visible while its files are missing, without anything to play") {
            val movie = library.addMovie("movie")
            val access = ContentAccess(setOf(library.libraryId(MediaKind.MOVIE)))
            mediaLinkDao.markMissing(mediaLinkDao.findByMetadataId(movie, access).mapNotNull(MediaLink::filePath), 1)

            queries
                .findMovieById(movie, access, includeLinks = true)
                .shouldNotBeNull()
                .mediaLinks
                .shouldBeEmpty()
            queries.findMovieById(movie, ContentAccess(emptySet())).shouldBeNull()
        }

        test("episodes are as visible as their show, and counts and the next episode only include allowed files") {
            val show = library.addShow("show", mapOf(1 to 5), hasFile = { _, episode -> episode <= 2 }, minAge = 12)
            val other = library.addDirectory(MediaKind.TV)
            val episodes = (1..5).map { MetadataId("show-s1e$it") }
            val double = library.addFile(episodes.subList(2, 4), show)
            library.addFile(episodes[4], show, directory = other)
            val user = library.addUser("user")
            val access = ContentAccess(setOf(library.libraryId(MediaKind.TV)), maxAge = 12)

            suspend fun unwatched(access: ContentAccess) = states.findStates(user, access, shows = listOf(show))[show]?.unwatchedCount
            unwatched(access) shouldBe 4
            unwatched(ContentAccess.All) shouldBe 5
            unwatched(ContentAccess(setOf(checkNotNull(other.libraryId)))) shouldBe 1
            unwatched(ContentAccess(maxAge = 6)) shouldBe null
            states
                .findTitles(show, access, includeSpecials = false)
                .shouldNotBeNull()
                .ids
                .shouldContainExactlyInAnyOrder(episodes)
            states.findTitles(show, ContentAccess(maxAge = 6), includeSpecials = false).shouldBeNull()
            queries.findEpisodeById(episodes[0], ContentAccess(maxAge = 6)).shouldBeNull()
            queries.findSeasonById(MetadataId("show-s1"), ContentAccess(maxAge = 6)).shouldBeNull()

            episodes.take(3).forEach { watchedMediaDao.markWatched(user, it) }

            suspend fun next(access: ContentAccess) =
                watching.findWatching(user, access, watchingLimit = 10, nextUpLimit = 10).nextUp.map { it.upNext.episode.id }
            next(access).shouldContainExactly(episodes[3])
            next(ContentAccess(maxAge = 6)).shouldBeEmpty()
            queries
                .findEpisodeById(episodes[3], access, includeLinks = true)
                .shouldNotBeNull()
                .mediaLinks
                .map(MediaLink::id)
                .shouldContainExactly(double)

            watchedMediaDao.markWatched(user, episodes[3])
            // The only episode that is left is in the other library.
            next(access).shouldBeEmpty()
            next(ContentAccess.All).shouldContainExactly(episodes[4])
            queries
                .findShowById(
                    show,
                    access,
                    includePlaybackStateForUser = user,
                ).shouldNotBeNull()
                .upNext
                .shouldNotBeNull()
                .episode.id shouldBe
                episodes[0]
        }

        test("what was started is only continued while it can be seen") {
            val user = library.addUser("user")
            library.addPosition(user, library.addMovie("adults", minAge = 18))
            library.addShow("show", mapOf(1 to 1), minAge = 18)
            library.addPosition(user, MetadataId("show-s1e1"))

            suspend fun started(access: ContentAccess) =
                watching
                    .findWatching(user, access, watchingLimit = 10, nextUpLimit = 10)
                    .currentlyWatching.playbackStates.size
            started(ContentAccess.All) shouldBe 2
            started(upTo12) shouldBe 0
        }

        test("the search is restricted before its limit") {
            repeat(5) { library.addMovie("same-$it", minAge = 18) }
            val visible = library.addMovie("same-title-that-matches-worse", minAge = 6)
            val person = tagsDao.insertTag("Same Person", TagType.PERSON, 1)
            val hiddenPeople = (1..5).map { tagsDao.insertTag("Same $it", TagType.PERSON, it + 1) }
            tagsDao.insertCredits(listOf(MetadataCredit(person, visible, CreditType.CAST, "", 0, null)))
            tagsDao.insertCredits(
                hiddenPeople.flatMap { id ->
                    (0..1).map { MetadataCredit(id, MetadataId("same-$it"), CreditType.CAST, "", 0, null) }
                },
            )
            val search = SearchableContentDao(db)

            search.search("same*", MediaType.MOVIE, limit = 1, access = upTo12).shouldContainExactly(visible)
            search.searchPeople("same*", limit = 1, access = upTo12).map { it.id }.shouldContainExactly(person)
            search.searchPeople("same*", limit = 1, access = ContentAccess.All).map { it.id } shouldBe hiddenPeople.take(1)

            queries.findPerson(hiddenPeople.first(), upTo12).shouldBeNull()
            queries.findPerson(hiddenPeople.first(), ContentAccess.All).shouldNotBeNull()
            queries
                .findPerson(person, upTo12)
                .shouldNotBeNull()
                .movies
                .map(Movie::id)
                .shouldContainExactly(visible)
        }

        test("the filters of a library only offer what is visible") {
            library.addMovie("adults", minAge = 18)
            library.addMovie("kids", minAge = 6)
            db.execute("UPDATE metadata SET content_rating = min_age")
            val movies = library.libraryId(MediaKind.MOVIE)

            metadataDao.findLibraryFilters(MediaType.MOVIE, movies, upTo12).contentRatings.shouldContainExactly("6")
            metadataDao.findLibraryFilters(MediaType.MOVIE, movies, ContentAccess.All).contentRatings.size shouldBe 2
            queries.findMovies(upTo12, libraryId = movies, query = LibraryQuery(contentRating = "18")).run {
                this.movies.shouldBeEmpty()
                total shouldBe 0
            }
        }

        test("shows are found with their episodes' files") {
            library.addShow("visible", mapOf(1 to 1), minAge = 6)
            library.addShow("hidden", mapOf(1 to 1), minAge = 18)
            val access = upTo12.copy(libraryIds = setOf(library.libraryId(MediaKind.TV)))
            queries
                .findShows(access, libraryId = library.libraryId(MediaKind.TV))
                .tvShows
                .map(TvShow::id)
                .shouldContainExactly(MetadataId("visible"))
            queries.findRecentlyAddedTv(10, access).map(TvShow::id).shouldContainExactly(MetadataId("visible"))
            library.addPosition(library.addUser("user"), MetadataId("hidden-s1e1"), 10.minutes)
            playbackStatesDao.findWithShowByUserId(UserId("user"), access).shouldBeEmpty()
        }
    })
