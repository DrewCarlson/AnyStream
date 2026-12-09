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
            val movieIds = searchableContentDao.search(query, MediaType.MOVIE, limit, access)
            val tvShowIds = searchableContentDao.search(query, MediaType.TV_SHOW, limit, access)
            val episodeIds = searchableContentDao.search(query, MediaType.TV_EPISODE, limit, access)
            val movies = findInOrder(movieIds, MediaType.MOVIE)
                .map(Metadata::toMovieModel)

            val tvShows = findInOrder(tvShowIds, MediaType.TV_SHOW)
                .map { showRecord ->
                    SearchResponse.TvShowResult(
                        tvShow = showRecord.toTvShowModel(),
                        seasonCount = mediaDao.countSeasonsForTvShow(showRecord.id),
                    )
                }
            val episodesDb = findInOrder(episodeIds, MediaType.TV_EPISODE)
                .map(Metadata::toTvEpisodeModel)
            val episodeShowIds = episodesDb.map(Episode::showId).distinct()
            val episodeShows = mediaDao
                .findAllByIdsAndType(episodeShowIds, MediaType.TV_SHOW)
                .map(Metadata::toTvShowModel)
                .associateBy(TvShow::id)
            val episodes = episodesDb.map { episode ->
                SearchResponse.EpisodeResult(
                    episode = episode,
                    tvShow = episodeShows.getValue(episode.showId),
                )
            }

            val searchIds = movies.map(Movie::id) + episodes.map { it.episode.id }
            val mediaLinks = mediaLinkDao
                .findFilesToPlay(searchIds, access, userId)
                .distinctBy(MediaLink::metadataId)
                .associateBy { it.metadataId!! }

            SearchResponse(
                movies = movies,
                tvShows = tvShows,
                episodes = episodes,
                mediaLink = mediaLinks,
                userStates = userMediaStateQueries.findStates(
                    userId = userId,
                    access = access,
                    titles = searchIds,
                    shows = (tvShowIds + episodeShowIds).distinct(),
                ),
                people = searchableContentDao.searchPeople(query, limit, access),
                collections = userId
                    ?.let { collectionQueries.search(words.filter(String::isNotEmpty), it, access, limit) }
                    .orEmpty(),
                music = MusicResults(
                    artists = musicDao.findArtistsById(
                        searchableContentDao.search(query, MediaType.MUSIC_ARTIST, limit, access),
                        access,
                    ),
                    albums = musicDao.findAlbumsById(searchableContentDao.search(query, MediaType.MUSIC_ALBUM, limit, access)),
                    tracks = musicDao.findTracksById(
                        searchableContentDao.search(query, MediaType.MUSIC_TRACK, limit, access),
                        access,
                    ),
                ),
                audiobooks = audiobookDao.findByIds(
                    searchableContentDao.search(query, MediaType.AUDIOBOOK, limit, access),
                    access,
                    userId,
                ),
                books = bookDao.findBooksById(searchableContentDao.search(query, MediaType.BOOK, limit, access), userId),
            )
        } catch (e: Throwable) {
            logger.error("Search query failed", e)
            SearchResponse()
        }
    }

    /** Keeps the best matches first. */
    private suspend fun findInOrder(
        ids: List<MetadataId>,
        type: MediaType,
    ): List<Metadata> = mediaDao.findAllByIdsAndType(ids, type).sortedBy { ids.indexOf(it.id) }
}
