/*
 * AnyStream
 * Copyright (C) 2022 AnyStream Maintainers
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
import anystream.data.UserMediaStateQueries
import anystream.db.AudiobookDao
import anystream.db.BookDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.MusicDao
import anystream.db.SearchableContentDao
import anystream.di.ServerScope
import anystream.models.*
import anystream.models.api.MusicResults
import anystream.models.api.SearchResponse
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.slf4j.LoggerFactory

@SingleIn(ServerScope::class)
@Inject
class SearchService(
    private val searchableContentDao: SearchableContentDao,
    private val mediaDao: MetadataDao,
    private val mediaLinkDao: MediaLinkDao,
    private val userMediaStateQueries: UserMediaStateQueries,
    private val collectionQueries: CollectionQueries,
    private val musicDao: MusicDao,
    private val audiobookDao: AudiobookDao,
    private val bookDao: BookDao,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    suspend fun search(
        inputQuery: String,
        limit: Int,
        access: ContentAccess,
        userId: UserId? = null,
    ): SearchResponse {
        val words = inputQuery
            .trim()
            .replace("\"", "")
            .split("\\s+".toRegex())
        val query = words.joinToString(" ", postfix = "*") { "\"$it\"" }
        return try {
            coroutineScope { findAll(words, query, limit, access, userId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logger.error("Search query failed", e)
            SearchResponse()
        }
    }

    private suspend fun CoroutineScope.findAll(
        words: List<String>,
        query: String,
        limit: Int,
        access: ContentAccess,
        userId: UserId?,
    ): SearchResponse {
        fun find(type: MediaType) = async { findPart("$type") { searchableContentDao.search(query, type, limit, access) } }
        val movieIds = find(MediaType.MOVIE)
        val tvShowIds = find(MediaType.TV_SHOW)
        val episodeIds = find(MediaType.TV_EPISODE)
        val artistIds = find(MediaType.MUSIC_ARTIST)
        val albumIds = find(MediaType.MUSIC_ALBUM)
        val trackIds = find(MediaType.MUSIC_TRACK)
        val audiobookIds = find(MediaType.AUDIOBOOK)
        val bookIds = find(MediaType.BOOK)
        val people = async { findPart("people") { searchableContentDao.searchPeople(query, limit, access) } }
        val collections = async {
            findPart("collections") {
                userId?.let { collectionQueries.search(words.filter(String::isNotEmpty), it, access, limit) }.orEmpty()
            }
        }
        val movies = findPart("movies") {
            findInOrder(movieIds.await(), MediaType.MOVIE).map(Metadata::toMovieModel)
        }
        val tvShows = findPart("shows") {
            findInOrder(tvShowIds.await(), MediaType.TV_SHOW).map { showRecord ->
                SearchResponse.TvShowResult(
                    tvShow = showRecord.toTvShowModel(),
                    seasonCount = mediaDao.countSeasonsForTvShow(showRecord.id),
                )
            }
        }
        val episodes = findPart("episodes") { findEpisodes(episodeIds.await()) }

        val searchIds = movies.map(Movie::id) + episodes.map { it.episode.id }
        val mediaLinks = mediaLinkDao
            .findFilesToPlay(searchIds, access, userId)
            .distinctBy(MediaLink::metadataId)
            .associateBy { it.metadataId!! }

        return SearchResponse(
            movies = movies,
            tvShows = tvShows,
            episodes = episodes,
            mediaLink = mediaLinks,
            userStates = userMediaStateQueries.findStates(
                userId = userId,
                access = access,
                titles = searchIds,
                shows = (tvShowIds.await() + episodes.map { it.tvShow.id }).distinct(),
            ),
            people = people.await(),
            collections = collections.await(),
            music = MusicResults(
                artists = findPart("artists") { musicDao.findArtistsById(artistIds.await(), access) },
                albums = findPart("albums") { musicDao.findAlbumsById(albumIds.await()) },
                tracks = findPart("tracks") { musicDao.findTracksById(trackIds.await(), access) },
            ),
            audiobooks = findPart("audiobooks") { audiobookDao.findByIds(audiobookIds.await(), access, userId) },
            books = findPart("books") { bookDao.findBooksById(bookIds.await(), userId) },
        )
    }

    /** A problem with one kind of title must not hide all others. */
    private suspend fun <T> findPart(
        name: String,
        find: suspend () -> List<T>,
    ): List<T> =
        try {
            find()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error("Search for {} failed", name, e)
            emptyList()
        }

    /** Those whose show is missing are left out. */
    private suspend fun findEpisodes(ids: List<MetadataId>): List<SearchResponse.EpisodeResult> {
        val episodes = findInOrder(ids, MediaType.TV_EPISODE).map(Metadata::toTvEpisodeModel)
        val shows = mediaDao
            .findAllByIdsAndType(episodes.map(Episode::showId).distinct(), MediaType.TV_SHOW)
            .map(Metadata::toTvShowModel)
            .associateBy(TvShow::id)
        return episodes.mapNotNull { episode -> shows[episode.showId]?.let { SearchResponse.EpisodeResult(episode, it) } }
    }

    /** Keeps the best matches first. */
    private suspend fun findInOrder(
        ids: List<MetadataId>,
        type: MediaType,
    ): List<Metadata> = mediaDao.findAllByIdsAndType(ids, type).sortedBy { ids.indexOf(it.id) }
}
