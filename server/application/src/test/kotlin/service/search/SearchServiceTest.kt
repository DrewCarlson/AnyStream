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
package anystream.service.search

import anystream.data.CollectionQueries
import anystream.data.MetadataDbQueries
import anystream.data.UserMediaStateQueries
import anystream.db.AudiobookDao
import anystream.db.BookDao
import anystream.db.CollectionDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.MusicDao
import anystream.db.PlaybackStatesDao
import anystream.db.PlaylistDao
import anystream.db.SearchableContentDao
import anystream.db.TagsDao
import anystream.db.TestLibrary
import anystream.db.WatchedMediaDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.models.ContentAccess
import anystream.models.CreditType
import anystream.models.Descriptor
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataCredit
import anystream.models.MetadataId
import anystream.models.Person
import anystream.models.TagType
import anystream.util.ObjectId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.mockk
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

class SearchServiceTest :
    FunSpec({

        val db by bindTestDatabase()
        val metadataDao by bindForTest({ MetadataDao(db) })
        val searchDao by bindForTest({ SearchableContentDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val library by bindForTest({ TestLibrary(db) })

        fun createService(
            musicDao: MusicDao = MusicDao(db, metadataDao, TagsDao(db), mediaLinkDao),
            titleDao: MetadataDao = metadataDao,
        ): SearchService {
            val playbackStatesDao = PlaybackStatesDao(db)
            val watchedMediaDao = WatchedMediaDao(db)
            val userStates = UserMediaStateQueries(db, metadataDao, playbackStatesDao, watchedMediaDao)
            val queries = MetadataDbQueries(db, metadataDao, TagsDao(db), mediaLinkDao, playbackStatesDao, watchedMediaDao, userStates)
            val collections = CollectionQueries(CollectionDao(db), metadataDao, PlaylistDao(db), queries, userStates)
            val audiobookDao = AudiobookDao(db, TagsDao(db), mediaLinkDao)
            val bookDao = BookDao(db, metadataDao, TagsDao(db), mediaLinkDao)
            return SearchService(searchDao, titleDao, mediaLinkDao, userStates, collections, musicDao, audiobookDao, bookDao)
        }
        val searchService by bindForTest({ createService() })

        fun createMovie(
            title: String,
            tmdbId: Int = 100,
        ): Metadata {
            val now = Clock.System.now()
            return Metadata(
                id = MetadataId(ObjectId.next()),
                title = title,
                overview = "A test movie",
                tmdbId = tmdbId,
                imdbId = "tt$tmdbId",
                runtime = 120.minutes,
                createdAt = now,
                updatedAt = now,
                mediaKind = MediaKind.MOVIE,
                mediaType = MediaType.MOVIE,
            )
        }

        fun createTvShow(
            title: String,
            tmdbId: Int = 200,
        ): Metadata {
            val now = Clock.System.now()
            return Metadata(
                id = MetadataId(ObjectId.next()),
                title = title,
                overview = "A test show",
                tmdbId = tmdbId,
                createdAt = now,
                updatedAt = now,
                mediaKind = MediaKind.TV,
                mediaType = MediaType.TV_SHOW,
            )
        }

        suspend fun addTitle(metadata: Metadata): MediaLinkId {
            metadataDao.insertMetadata(metadata)
            return library.addFile(metadata.id)
        }

        test("search returns empty response for no matches") {
            val result = searchService.search("nonexistent", limit = 10, access = ContentAccess.All)

            result.movies.shouldBeEmpty()
            result.tvShows.shouldBeEmpty()
            result.episodes.shouldBeEmpty()
            result.mediaLink.shouldBeEmpty()
        }

        test("search finds movies") {
            val movie = createMovie("The Shawshank Redemption")
            addTitle(movie)

            val result = searchService.search("Shawshank", limit = 10, access = ContentAccess.All)

            result.movies shouldHaveSize 1
            result.movies.first().title shouldBe "The Shawshank Redemption"
        }

        test("the best matches come first") {
            // The oldest record is the worst match.
            val titles = listOf("Alien and many other words in a long title", "Alien Covenant", "Alien")
            titles.forEachIndexed { index, title -> addTitle(createMovie(title, tmdbId = 100 + index)) }

            searchService.search("alien", limit = 10, access = ContentAccess.All).movies.map { it.title } shouldBe titles.reversed()
        }

        test("search returns the video of a movie with subtitles") {
            val movie = createMovie("Subtitled")
            val video = addTitle(movie)
            library.addFile(movie.id, descriptor = Descriptor.SUBTITLE)

            searchService.search("Subtitled", limit = 10, access = ContentAccess.All).mediaLink[movie.id]?.id shouldBe video
        }

        test("search leaves out what has no file") {
            val show = createTvShow("Missing Show")
            metadataDao.insertMetadata(createMovie("Missing Movie"))
            metadataDao.insertMetadata(show)
            val episodes = (1..2).map { number ->
                show.copy(
                    id = MetadataId("episode$number"),
                    rootId = show.id,
                    parentId = show.id,
                    parentIndex = 1,
                    index = number,
                    title = "Missing Episode $number",
                    mediaType = MediaType.TV_EPISODE,
                    tmdbId = null,
                )
            }
            episodes.forEach { metadataDao.insertMetadata(it) }
            searchService.search("Missing", limit = 10, access = ContentAccess.All).hasResult() shouldBe false

            library.addFile(episodes[0].id, show.id)
            val result = searchService.search("Missing", limit = 10, access = ContentAccess.All)
            result.movies.shouldBeEmpty()
            result.tvShows.map { it.tvShow.id } shouldBe listOf(show.id)
            result.episodes.map { it.episode.id } shouldBe listOf(episodes[0].id)
        }

        test("a problem with one kind of title doesn't hide the others") {
            val movie = createMovie("Missing Movie")
            addTitle(movie)
            val show = createTvShow("Missing Show")
            metadataDao.insertMetadata(show)
            val episode = show.copy(
                id = MetadataId("episode"),
                rootId = show.id,
                parentId = show.id,
                parentIndex = 1,
                index = 1,
                title = "Missing Episode",
                mediaType = MediaType.TV_EPISODE,
                tmdbId = null,
            )
            metadataDao.insertMetadata(episode)
            library.addFile(episode.id, show.id)

            val musicDao = mockk<MusicDao> {
                coEvery { findArtistsById(any(), any()) } throws IllegalStateException("Broken")
                coEvery { findAlbumsById(any()) } returns emptyList()
                coEvery { findTracksById(any(), any()) } returns emptyList()
            }
            createService(musicDao).search("Missing", limit = 10, access = ContentAccess.All).run {
                movies.map { it.id } shouldBe listOf(movie.id)
                tvShows.map { it.tvShow.id } shouldBe listOf(show.id)
                episodes.map { it.episode.id } shouldBe listOf(episode.id)
                music.artists.shouldBeEmpty()
            }

            // The show was just deleted.
            val titleDao = mockk<MetadataDao> {
                coEvery { findAllByIdsAndType(any(), any()) } returns emptyList()
                coEvery { findAllByIdsAndType(any(), MediaType.MOVIE) } returns listOf(movie)
                coEvery { findAllByIdsAndType(any(), MediaType.TV_EPISODE) } returns listOf(episode)
            }
            createService(titleDao = titleDao).search("Missing", limit = 10, access = ContentAccess.All).run {
                movies.map { it.id } shouldBe listOf(movie.id)
                episodes.shouldBeEmpty()
            }
        }

        test("search finds people in the library") {
            val movie = createMovie("Unrelated")
            addTitle(movie)
            val tagsDao = TagsDao(db)
            val person = tagsDao.insertTag("Some One", TagType.PERSON, 1)
            tagsDao.insertCredits(listOf(MetadataCredit(person, movie.id, CreditType.CAST, "Hero", order = 0, job = null)))

            val result = searchService.search("one so", limit = 10, access = ContentAccess.All)
            result.people shouldBe listOf(Person(person, "Some One", 1))
            result.hasResult() shouldBe true
        }

        test("search finds tv shows") {
            val show = createTvShow("Breaking Bad")
            addTitle(show)

            val result = searchService.search("Breaking Bad", limit = 10, access = ContentAccess.All)

            result.tvShows shouldHaveSize 1
            result.tvShows
                .first()
                .tvShow.name shouldBe "Breaking Bad"
        }

        test("search sanitizes quotes in input") {
            val movie = createMovie("Test Movie")
            addTitle(movie)

            // Input with embedded quotes should not cause SQL errors
            val result = searchService.search("\"Test\" \"Movie\"", limit = 10, access = ContentAccess.All)

            result.movies shouldHaveSize 1
        }

        test("search handles leading and trailing whitespace") {
            val movie = createMovie("Whitespace Test")
            addTitle(movie)

            val result = searchService.search("  Whitespace Test  ", limit = 10, access = ContentAccess.All)

            result.movies shouldHaveSize 1
        }

        test("search handles multi-word queries") {
            val movie = createMovie("Lord of the Rings")
            addTitle(movie)

            val result = searchService.search("Lord Rings", limit = 10, access = ContentAccess.All)

            result.movies shouldHaveSize 1
        }

        test("search returns movies and shows simultaneously") {
            val movie = createMovie("Batman Movie", tmdbId = 101)
            val show = createTvShow("Batman Series", tmdbId = 201)
            addTitle(movie)
            addTitle(show)

            val result = searchService.search("Batman", limit = 10, access = ContentAccess.All)

            result.movies shouldHaveSize 1
            result.tvShows shouldHaveSize 1
        }

        test("search respects limit") {
            (1..5).forEach { i ->
                addTitle(createMovie("Action Film $i", tmdbId = 100 + i))
            }

            val result = searchService.search("Action Film", limit = 2, access = ContentAccess.All)

            result.movies shouldHaveSize 2
        }

        test("search with empty query returns empty results") {
            val movie = createMovie("Some Movie")
            addTitle(movie)

            val result = searchService.search("", limit = 10, access = ContentAccess.All)

            result.movies.shouldBeEmpty()
            result.tvShows.shouldBeEmpty()
            result.episodes.shouldBeEmpty()
        }
    })
