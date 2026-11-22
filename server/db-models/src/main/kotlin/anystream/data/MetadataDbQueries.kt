/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.data

import anystream.db.*
import anystream.db.pojos.*
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.METADATA
import anystream.db.util.*
import anystream.di.ServerScope
import anystream.models.*
import anystream.models.PlaybackState
import anystream.models.api.*
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import org.jooq.DSLContext

@SingleIn(ServerScope::class)
@Inject
class MetadataDbQueries(
    private val db: DSLContext,
    val metadataDao: MetadataDao,
    private val tagsDao: TagsDao,
    private val mediaLinkDao: MediaLinkDao,
    private val playbackStatesDao: PlaybackStatesDao,
    private val watchedMediaDao: WatchedMediaDao,
    private val userMediaStateQueries: UserMediaStateQueries,
) {
    private val extrasQueries = MediaExtrasQueries(db)

    suspend fun findMovies(
        includeLinks: Boolean = false,
        limit: Int = 0,
        offset: Int = 0,
        libraryId: LibraryId? = null,
        query: LibraryQuery = LibraryQuery(),
        userId: UserId? = null,
    ): MoviesResponse {
        val titles = metadataDao.findLibraryTitles(MediaType.MOVIE, libraryId, query, userId)
        val records = findPage(titles, MediaType.MOVIE, limit, offset)
        val movies = records.map(Metadata::toMovieModel)
        val mediaLinkRecords = if (includeLinks && records.isNotEmpty()) {
            db
                .select(MEDIA_LINK)
                .from(MEDIA_LINK)
                .where(MEDIA_LINK.METADATA_ID.`in`(records.map(Metadata::id)))
                .and(MEDIA_LINK.DESCRIPTOR.`in`(PLAYABLE_DESCRIPTORS))
                .and(isPresent())
                .fetchAsync()
                .thenApplyAsync {
                    it.map { row -> row.intoType<MediaLink>() }
                }.await()
                .associateBy { checkNotNull(it.metadataId) }
        } else {
            emptyMap()
        }

        return MoviesResponse(
            movies = movies,
            mediaLinks = mediaLinkRecords,
            limit = limit,
            offset = offset,
            total = titles.size,
            userStates = userMediaStateQueries.findStates(userId, titles = movies.map(Movie::id)),
        )
    }

    /** @param limit 0 for all titles after [offset]. */
    private suspend fun findPage(
        titles: List<LibraryTitle>,
        type: MediaType,
        limit: Int,
        offset: Int,
    ): List<Metadata> {
        val ids = titles.drop(offset).take(if (limit == 0) titles.size else limit).map(LibraryTitle::id)
        val records = metadataDao.findAllByIdsAndType(ids, type).associateBy(Metadata::id)
        return ids.mapNotNull(records::get)
    }

    suspend fun findMediaById(
        metadataId: MetadataId,
        includeLinks: Boolean = false,
        includePlaybackStateForUser: UserId? = null,
        fileId: MediaLinkId? = null,
    ): MediaLookupResponse? {
        return when (metadataDao.findType(metadataId)) {
            MediaType.MOVIE -> findMovieById(metadataId, includeLinks, includePlaybackStateForUser)
            MediaType.TV_SHOW -> findShowById(metadataId, includeLinks, includePlaybackStateForUser)
            MediaType.TV_EPISODE -> findEpisodeById(metadataId, includeLinks, includePlaybackStateForUser, fileId)
            MediaType.TV_SEASON -> findSeasonById(metadataId, includeLinks, includePlaybackStateForUser)
            null -> null
        }
    }

    suspend fun findMovieById(
        movieId: MetadataId,
        includeLinks: Boolean = false,
        includePlaybackStateForUser: UserId? = null,
    ): MovieResponse? {
        val mediaRecord = metadataDao.findByIdAndType(movieId, MediaType.MOVIE) ?: return null
        val mediaLinks = if (includeLinks) {
            mediaLinkDao.findByMetadataId(mediaRecord.id)
        } else {
            emptyList()
        }
        val playbackState = includePlaybackStateForUser?.let { userId ->
            playbackStatesDao.findByUserIdAndMetadataId(userId, movieId)
        }

        val genres = tagsDao.findGenresForMetadata(movieId)
        val companies = tagsDao.findCompaniesForMetadata(movieId)
        val (cast, crew) = tagsDao.findCastAndCrewForMetadata(movieId)
        val extras = extrasQueries.findExtras(mediaRecord)
        val listedMovies = extras.related.movies + extras.collection?.movies.orEmpty()

        return MovieResponse(
            movie = mediaRecord.toMovieModel(),
            mediaLinks = mediaLinks,
            playbackState = playbackState,
            genres = genres,
            companies = companies,
            cast = cast,
            crew = crew,
            streamEncodings = mediaLinks.associate { link ->
                link.id to mediaLinkDao.findStreamEncodings(link.id)
            },
            userStates = userMediaStateQueries.findStates(
                userId = includePlaybackStateForUser,
                titles = (listedMovies.map(Movie::id) + movieId).distinct(),
            ),
            extras = extras,
            libraryId = mediaLinkDao.findLibraryId(movieId),
        )
    }

    suspend fun findShows(
        includeLinks: Boolean = false,
        limit: Int = 0,
        offset: Int = 0,
        libraryId: LibraryId? = null,
        query: LibraryQuery = LibraryQuery(),
        userId: UserId? = null,
    ): TvShowsResponse {
        val titles = metadataDao.findLibraryTitles(MediaType.TV_SHOW, libraryId, query, userId)
        val mediaRecords = findPage(titles, MediaType.TV_SHOW, limit, offset)
        val mediaLinks = if (includeLinks && mediaRecords.isNotEmpty()) {
            val showIds = mediaRecords.map(Metadata::id)
            mediaLinkDao.findByRootMetadataIds(showIds)
        } else {
            emptyList()
        }

        return TvShowsResponse(
            tvShows = mediaRecords.map(Metadata::toTvShowModel),
            mediaLinks = mediaLinks,
            total = titles.size,
            userStates = userMediaStateQueries.findStates(userId, shows = mediaRecords.map(Metadata::id)),
        )
    }

    suspend fun findPerson(
        personId: TagId,
        userId: UserId? = null,
    ): PersonResponse? {
        val person = tagsDao.findPerson(personId) ?: return null
        val credits = tagsDao.findTitleCredits(personId)
        val titles = metadataDao.findPlayableTitles(credits.map(MetadataCredit::metadataId).distinct())
        val titleIds = titles.map(Metadata::id).toSet()
        val creditsByTitle = credits.filter { it.metadataId in titleIds }.groupBy(MetadataCredit::metadataId)
        val (movies, tvShows) = titles.partition { it.mediaType == MediaType.MOVIE }
        return PersonResponse(
            person = person,
            movies = movies.map(Metadata::toMovieModel),
            tvShows = tvShows.map(Metadata::toTvShowModel),
            characters = creditsByTitle
                .mapValues { (_, credits) -> credits.mapNotNull { it.character?.ifBlank { null } }.distinct() }
                .filterValues { it.isNotEmpty() },
            jobs = creditsByTitle
                .mapValues { (_, credits) -> credits.mapNotNull(MetadataCredit::job).distinct() }
                .filterValues { it.isNotEmpty() },
            userStates = userMediaStateQueries.findStates(
                userId = userId,
                titles = movies.map(Metadata::id),
                shows = tvShows.map(Metadata::id),
            ),
        )
    }

    suspend fun findShowById(
        showId: MetadataId,
        includeLinks: Boolean = false,
        includePlaybackStateForUser: UserId? = null,
    ): TvShowResponse? {
        val show = metadataDao.findByIdAndType(showId, MediaType.TV_SHOW) ?: return null
        // Most shows have specials on record, but few libraries have any of them.
        val seasons = metadataDao
            .findAllByParentIdAndType(showId, MediaType.TV_SEASON)
            .filter { it.index != 0 || hasPlayableEpisode(it.id) }
        val mediaLinks = if (includeLinks && seasons.isNotEmpty()) {
            val seasonIds = seasons.map(Metadata::id)
            mediaLinkDao.findByMetadataIds(seasonIds + show.id)
        } else {
            emptyList()
        }
        val upNext = includePlaybackStateForUser?.let { userId -> findUpNext(userId, showId) }
        val (cast, crew) = tagsDao.findCastAndCrewForMetadata(showId)
        val extras = extrasQueries.findExtras(show)
        return TvShowResponse(
            tvShow = show.toTvShowModel(),
            mediaLinks = mediaLinks,
            seasons = seasons.map(Metadata::toTvSeasonModel),
            genres = tagsDao.findGenresForMetadata(showId),
            companies = tagsDao.findCompaniesForMetadata(showId),
            cast = cast,
            crew = crew,
            playbackState = upNext?.playbackState,
            upNext = upNext,
            userStates = userMediaStateQueries.findStates(
                userId = includePlaybackStateForUser,
                titles = listOfNotNull(upNext?.episode?.id),
                shows = extras.related.tvShows.map(TvShow::id) + showId,
                seasons = seasons.map(Metadata::id),
            ),
            extras = extras,
            libraryId = mediaLinkDao.findLibraryId(showId),
        )
    }

    private suspend fun hasPlayableEpisode(seasonId: MetadataId): Boolean {
        val episodeIds = metadataDao.findAllByParentIdAndType(seasonId, MediaType.TV_EPISODE).map(Metadata::id)
        return mediaLinkDao.findByMetadataIds(episodeIds).any { it.descriptor.isMediaFileLink() }
    }

    private suspend fun findUpNext(
        userId: UserId,
        showId: MetadataId,
        seasonId: MetadataId? = null,
    ): UpNext? {
        val episodes = findEpisodesByShow(showId)
        val episodeIds = episodes.map(Episode::id)
        return findUpNext(
            episodes = episodes,
            mediaLinks = mediaLinkDao.findByMetadataIds(episodeIds).filter { it.descriptor.isMediaFileLink() },
            playbackStates = playbackStatesDao.findByUserIdAndMetadataIds(userId, episodeIds),
            watchedAt = watchedMediaDao.findWatchedAt(userId, episodeIds),
            seasonId = seasonId,
        )
    }

    suspend fun findSeasonById(
        seasonId: MetadataId,
        includeLinks: Boolean = false,
        includePlaybackStateForUser: UserId? = null,
    ): SeasonResponse? {
        val seasonRecord = metadataDao.findByIdAndType(seasonId, MediaType.TV_SEASON) ?: return null
        val tvShowId = checkNotNull(seasonRecord.parentId)
        val tvShowRecord = metadataDao.findByIdAndType(tvShowId, MediaType.TV_SHOW) ?: return null
        val episodeRecords = metadataDao.findAllByParentIdAndType(seasonId, MediaType.TV_EPISODE)
        val mediaLinks = if (includeLinks) {
            val searchIds = episodeRecords.map(Metadata::id) + tvShowId + seasonId
            mediaLinkDao
                .findByMetadataIds(searchIds)
                .filter { it.descriptor.isMediaFileLink() }
                .preferReady()
                .distinctBy(MediaLink::metadataId)
                .associateBy { checkNotNull(it.metadataId) }
        } else {
            emptyMap()
        }
        val episodeIds = episodeRecords.map(Metadata::id)
        val playbackStates = includePlaybackStateForUser
            ?.let { userId -> playbackStatesDao.findByUserIdAndMetadataIds(userId, episodeIds) }
            .orEmpty()
        val watchedEpisodeIds = includePlaybackStateForUser
            ?.let { userId -> watchedMediaDao.findWatchedAt(userId, episodeIds).keys }
            .orEmpty()
        val upNext = includePlaybackStateForUser?.let { userId -> findUpNext(userId, tvShowId, seasonId) }
        val (cast, crew) = tagsDao.findCastAndCrewForMetadata(tvShowId)
        return SeasonResponse(
            season = seasonRecord.toTvSeasonModel(),
            cast = cast,
            crew = crew,
            show = tvShowRecord.toTvShowModel(),
            episodes = episodeRecords.map(Metadata::toTvEpisodeModel),
            mediaLinkMap = mediaLinks,
            streamEncodings = mediaLinkDao.findStreamEncodings(mediaLinks.values.map(MediaLink::id)),
            playbackState = playbackStates.maxByOrNull(PlaybackState::updatedAt),
            playbackStates = playbackStates,
            watchedEpisodeIds = watchedEpisodeIds,
            upNext = upNext,
            userStates = userMediaStateQueries.findStates(
                userId = includePlaybackStateForUser,
                titles = (episodeIds + listOfNotNull(upNext?.episode?.id)).distinct(),
                shows = listOf(tvShowId),
                seasons = listOf(seasonId),
            ),
        )
    }

    /** @param fileId the file to describe, by default the one that is played. */
    suspend fun findEpisodeById(
        episodeId: MetadataId,
        includeLinks: Boolean = false,
        includePlaybackStateForUser: UserId? = null,
        fileId: MediaLinkId? = null,
    ): EpisodeResponse? {
        val episodeRecord = metadataDao.findByIdAndType(episodeId, MediaType.TV_EPISODE) ?: return null
        val showRecord = metadataDao.find(checkNotNull(episodeRecord.rootId)) ?: return null
        val mediaLinks = if (includeLinks) {
            mediaLinkDao.findByMetadataId(episodeId)
        } else {
            emptyList()
        }
        val playbackState = includePlaybackStateForUser?.let { userId ->
            playbackStatesDao.findByUserIdAndMetadataId(userId, episodeId)
        }
        val streamEncodings = mediaLinkDao.findStreamEncodings(mediaLinks.map(MediaLink::id))
        val (cast, crew) = tagsDao.findCastAndCrewForMetadata(listOf(showRecord.id, episodeId))
        val episode = episodeRecord.toTvEpisodeModel()
        val siblings = findEpisodesByShow(showRecord.id)
            .filter { (it.seasonNumber == 0) == (episode.seasonNumber == 0) }
            .sortedWith(EPISODE_ORDER)
        val siblingIds = siblings.map(Episode::id)
        val siblingLinks = mediaLinkDao.findByMetadataIds(siblingIds).filter { it.descriptor.isMediaFileLink() }
        val siblingStates = includePlaybackStateForUser
            ?.let { userId -> playbackStatesDao.findByUserIdAndMetadataIds(userId, siblingIds) }
            .orEmpty()

        fun episodesOf(fileId: MediaLinkId?): List<Episode> {
            val ids = siblingLinks.filter { it.id == fileId }.map(MediaLink::metadataId)
            return siblings.filter { it.id in ids }
        }

        val playedFileId = fileId ?: findPlayable(listOf(episode), siblingLinks, siblingStates)?.mediaLinkId
        val fileEpisodes = episodesOf(playedFileId).ifEmpty { listOf(episode) }
        val before = siblings.subList(0, siblings.indexOfFirst { it.id == fileEpisodes.first().id })
        val after = siblings.drop(siblings.indexOfFirst { it.id == fileEpisodes.last().id } + 1)
        val previousEpisode = before.lastOrNull()
        val nextEpisode = after.firstOrNull()
        val previousPlayable = findPlayable(before.asReversed(), siblingLinks, siblingStates)
            ?.let { UpNext(episodesOf(it.mediaLinkId).first(), it.mediaLinkId, it.playbackState) }
        val nextPlayable = findPlayable(after, siblingLinks, siblingStates)
        val listedEpisodes = fileEpisodes +
            listOfNotNull(episode, previousEpisode, nextEpisode, previousPlayable?.episode, nextPlayable?.episode)
        return EpisodeResponse(
            episode = episode,
            show = showRecord.toTvShowModel(),
            cast = cast,
            crew = crew,
            mediaLinks = mediaLinks,
            playbackState = playbackState,
            previousEpisode = previousEpisode,
            nextEpisode = nextEpisode,
            previousPlayable = previousPlayable,
            nextPlayable = nextPlayable,
            fileEpisodes = fileEpisodes.takeIf { it.size > 1 }.orEmpty(),
            streamEncodings = streamEncodings,
            userStates = userMediaStateQueries.findStates(
                userId = includePlaybackStateForUser,
                titles = listedEpisodes.map(Episode::id).distinct(),
                shows = listOf(showRecord.id),
            ),
        )
    }

    suspend fun findRecentlyAddedMovies(limit: Int): Map<Movie, MediaLink?> {
        return db
            .select(METADATA.asterisk(), MEDIA_LINK.asterisk())
            .from(METADATA)
            .join(MEDIA_LINK)
            .on(
                METADATA.ID
                    .eq(MEDIA_LINK.METADATA_ID)
                    .and(MEDIA_LINK.DESCRIPTOR.eq(Descriptor.VIDEO))
                    .and(isPresent()),
            ).where(METADATA.MEDIA_TYPE.eq(MediaType.MOVIE))
            // Movies can have several files.
            .groupBy(METADATA.ID)
            .orderBy(METADATA.CREATED_AT.desc())
            .limit(limit)
            .fetchAsync()
            .thenApplyAsync { result ->
                result.intoMap(
                    { it.into(METADATA).into(Metadata::class.java).toMovieModel() },
                    { it.into(MEDIA_LINK).into(MediaLink::class.java) },
                )
            }.await()
    }

    suspend fun findRecentlyAddedTv(limit: Int): List<TvShow> {
        return metadataDao.findRecentlyAdded(MediaType.TV_SHOW, limit).map(Metadata::toTvShowModel)
    }

    suspend fun findMediaRefByFilePath(path: String): MediaLink? {
        return mediaLinkDao.findByFilePath(path)
    }

    suspend fun findMediaLinksByMetadataId(metadataId: MetadataId): List<MediaLink> {
        return mediaLinkDao.findByMetadataId(metadataId)
    }

    suspend fun findMediaLinksByMetadataIds(metadataIds: List<MetadataId>): List<MediaLink> {
        return mediaLinkDao.findByMetadataIds(metadataIds)
    }

    suspend fun findMovieByTmdbId(tmdbId: Int): Movie? {
        return metadataDao.findByTmdbIdAndType(tmdbId, MediaType.MOVIE)?.toMovieModel()
    }

    suspend fun findMoviesByTmdbId(tmdbIds: List<Int>): List<Movie> {
        return metadataDao.findAllByTmdbIdsAndType(tmdbIds, MediaType.MOVIE).map(Metadata::toMovieModel)
    }

    suspend fun findTvShowByTmdbId(tmdbId: Int): TvShow? {
        return metadataDao.findByTmdbIdAndType(tmdbId, MediaType.TV_SHOW)?.toTvShowModel()
    }

    suspend fun findTvSeasonsByTvShowId(tvShowId: MetadataId): List<Metadata> {
        return metadataDao.findAllByParentIdAndType(tvShowId, MediaType.TV_SEASON)
    }

    suspend fun findTvShowsByTmdbId(tmdbIds: List<Int>): List<TvShow> {
        if (tmdbIds.isEmpty()) return emptyList()
        return metadataDao.findAllByTmdbIdsAndType(tmdbIds, MediaType.TV_SHOW).map(Metadata::toTvShowModel)
    }

    suspend fun findEpisodesByShow(
        showId: MetadataId,
        seasonNumber: Int? = null,
    ): List<Episode> {
        return if (seasonNumber == null) {
            metadataDao.findAllByRootIdAndType(showId, MediaType.TV_EPISODE)
        } else {
            metadataDao.findAllByRootIdAndParentIndexAndType(showId, seasonNumber, MediaType.TV_EPISODE)
        }.map(Metadata::toTvEpisodeModel)
    }

    suspend fun findMediaById(metadataId: MetadataId): FindMediaResult {
        val mediaRecord = metadataDao.find(metadataId) ?: return FindMediaResult()
        return when (mediaRecord.mediaType) {
            MediaType.MOVIE -> FindMediaResult(movie = mediaRecord.toMovieModel())
            MediaType.TV_SHOW -> FindMediaResult(tvShow = mediaRecord.toTvShowModel())
            MediaType.TV_EPISODE -> FindMediaResult(episode = mediaRecord.toTvEpisodeModel())
            MediaType.TV_SEASON -> FindMediaResult(season = mediaRecord.toTvSeasonModel())
        }
    }

    suspend fun insertMovie(movie: Movie): Metadata {
        val movieRecord = movie.toMetadataDb()
        val id = metadataDao.insertMetadata(movieRecord)
        return movieRecord.copy(id = id)
    }

    suspend fun insertCredits(
        metadataId: MetadataId,
        credits: Map<Person, List<MetadataCredit>>,
    ): Map<Person, List<MetadataCredit>> {
        if (credits.isEmpty()) {
            return emptyMap()
        }
        val dbCredits = credits
            .map { (person, credits) ->
                val dbPerson = if (person.id.value.isBlank()) {
                    person.tmdbId?.let { tagsDao.findPersonByTmdbId(it) }
                        ?: person.copy(id = tagsDao.insertTag(person.name, TagType.PERSON, person.tmdbId))
                } else {
                    person
                }
                dbPerson to credits.map { credit ->
                    credit.copy(
                        metadataId = metadataId,
                        personId = dbPerson.id,
                    )
                }
            }.toMap()
        tagsDao.insertCredits(dbCredits.values.flatten())
        return dbCredits
    }

    suspend fun insertTvShow(
        tvShow: Metadata,
        tvSeasons: List<Metadata>,
        episodes: List<Metadata>,
    ) {
        metadataDao.insertMetadata(listOf(tvShow) + tvSeasons + episodes)
    }

    suspend fun deleteMovie(metadataId: MetadataId): Boolean {
        metadataDao.deleteById(metadataId)
        return true
    }

    suspend fun deleteTvShow(metadataId: MetadataId): Boolean {
        mediaLinkDao.deleteByRootMetadataId(metadataId)
        metadataDao.deleteByRootId(metadataId)
        metadataDao.deleteById(metadataId)
        return true
    }

    suspend fun deleteLinksByContentId(metadataId: MetadataId) {
        mediaLinkDao.deleteByMetadataId(metadataId)
    }

    suspend fun deleteLinksByRootContentId(metadataId: MetadataId) {
        mediaLinkDao.deleteByRootMetadataId(metadataId)
    }

    data class FindMediaResult(
        val movie: Movie? = null,
        val tvShow: TvShow? = null,
        val episode: Episode? = null,
        val season: TvSeason? = null,
    ) {
        fun hasResult(): Boolean {
            return movie != null || tvShow != null || episode != null || season != null
        }
    }
}
