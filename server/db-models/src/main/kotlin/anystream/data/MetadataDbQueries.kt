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
import anystream.di.ServerScope
import anystream.models.*
import anystream.models.PlaybackState
import anystream.models.api.*
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import org.jooq.DSLContext
import kotlin.random.Random
import kotlin.time.Duration

/** SQLite limits the variables of a query. */
private const val RANDOM_CANDIDATES = 200

/** What the API returns about titles, always restricted to what the user can see. */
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
    private val watchlistDao = WatchlistDao(db)
    private val newEpisodesDao = NewEpisodesDao(db)
    private val upcomingEpisodesDao = UpcomingEpisodesDao(db)
    private val playlistDao = PlaylistDao(db)
    private val collectionDao = CollectionDao(db)
    private val ratingDao = UserRatingDao(db)
    private val logoDao = TitleLogoDao(db)
    private val showOrderDao = ShowOrderDao(db)

    suspend fun findMovies(
        access: ContentAccess,
        includeLinks: Boolean = false,
        limit: Int = 0,
        offset: Int = 0,
        libraryId: LibraryId? = null,
        query: LibraryQuery = LibraryQuery(),
        userId: UserId? = null,
    ): MoviesResponse {
        val titles = metadataDao.findLibraryTitles(MediaType.MOVIE, libraryId, access, query, userId)
        val records = findPage(titles, MediaType.MOVIE, limit, offset)
        val movies = records.map(Metadata::toMovieModel)
        val mediaLinks = if (includeLinks) findFirstFiles(records.map(Metadata::id), access, userId) else emptyMap()

        return MoviesResponse(
            movies = movies,
            mediaLinks = mediaLinks,
            limit = limit,
            offset = offset,
            total = titles.size,
            userStates = userMediaStateQueries.findStates(userId, access, titles = movies.map(Movie::id)),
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
        access: ContentAccess,
        includeLinks: Boolean = false,
        includePlaybackStateForUser: UserId? = null,
        fileId: MediaLinkId? = null,
    ): MediaLookupResponse? {
        return when (metadataDao.findType(metadataId, access)) {
            MediaType.MOVIE -> findMovieById(metadataId, access, includeLinks, includePlaybackStateForUser)

            MediaType.TV_SHOW -> findShowById(metadataId, access, includeLinks, includePlaybackStateForUser)

            MediaType.TV_EPISODE -> findEpisodeById(metadataId, access, includeLinks, includePlaybackStateForUser, fileId)

            MediaType.TV_SEASON -> findSeasonById(metadataId, access, includeLinks, includePlaybackStateForUser)

            // They have models of their own, see MusicDao, AudiobookDao and BookDao.
            MediaType.MUSIC_ARTIST, MediaType.MUSIC_ALBUM, MediaType.MUSIC_TRACK, MediaType.AUDIOBOOK, MediaType.BOOK, null -> null
        }
    }

    suspend fun findMovieById(
        movieId: MetadataId,
        access: ContentAccess,
        includeLinks: Boolean = false,
        includePlaybackStateForUser: UserId? = null,
    ): MovieResponse? {
        val mediaRecord = metadataDao.find(movieId, access)?.takeIf { it.mediaType == MediaType.MOVIE } ?: return null
        val mediaLinks = if (includeLinks) {
            mediaLinkDao.inPlayingOrder(mediaLinkDao.findByMetadataId(mediaRecord.id, access), includePlaybackStateForUser)
        } else {
            emptyList()
        }
        val playbackState = includePlaybackStateForUser?.let { userId ->
            playbackStatesDao.findByUserIdAndMetadataId(userId, movieId, access)
        }

        val streamEncodings = mediaLinkDao.findStreamEncodings(mediaLinks.map(MediaLink::id))
        val genres = tagsDao.findGenresForMetadata(movieId)
        val companies = tagsDao.findCompaniesForMetadata(movieId)
        val (cast, crew) = tagsDao.findCastAndCrewForMetadata(movieId)
        val extras = extrasQueries.findExtras(mediaRecord, access)
        val listedMovies = extras.related.movies + extras.collection?.movies.orEmpty()

        return MovieResponse(
            movie = mediaRecord.toMovieModel(),
            mediaLinks = mediaLinks,
            playbackState = playbackState,
            genres = genres,
            companies = companies,
            cast = cast,
            crew = crew,
            streamEncodings = streamEncodings,
            userStates = userMediaStateQueries.findStates(
                userId = includePlaybackStateForUser,
                access = access,
                titles = (listedMovies.map(Movie::id) + movieId).distinct(),
            ),
            extras = extras,
            libraryId = mediaLinkDao.findLibraryId(movieId, access),
            inWatchlist = includePlaybackStateForUser?.let { watchlistDao.contains(it, movieId) },
            personalRating = includePlaybackStateForUser?.let { PersonalRating(ratingDao.find(it, movieId)) },
            averageRating = ratingDao.findAverage(movieId),
            hasLogo = movieId in logoDao.findWithLogo(listOf(movieId)),
            collections = collectionDao.findWithTitle(movieId, access),
            bonusFiles = if (includeLinks) findBonusFiles(mediaRecord, access) else emptyList(),
            filePositions = findFilePositions(mediaLinks, streamEncodings, includePlaybackStateForUser),
        )
    }

    suspend fun findShows(
        access: ContentAccess,
        includeLinks: Boolean = false,
        limit: Int = 0,
        offset: Int = 0,
        libraryId: LibraryId? = null,
        query: LibraryQuery = LibraryQuery(),
        userId: UserId? = null,
    ): TvShowsResponse {
        val titles = metadataDao.findLibraryTitles(MediaType.TV_SHOW, libraryId, access, query, userId)
        val mediaRecords = findPage(titles, MediaType.TV_SHOW, limit, offset)
        val mediaLinks = if (includeLinks && mediaRecords.isNotEmpty()) {
            val showIds = mediaRecords.map(Metadata::id)
            mediaLinkDao.findByRootMetadataIds(showIds, access)
        } else {
            emptyList()
        }

        return TvShowsResponse(
            tvShows = mediaRecords.map(Metadata::toTvShowModel),
            mediaLinks = mediaLinks,
            total = titles.size,
            userStates = userMediaStateQueries.findStates(userId, access, shows = mediaRecords.map(Metadata::id)),
        )
    }

    suspend fun findPerson(
        personId: TagId,
        access: ContentAccess,
        userId: UserId? = null,
    ): PersonResponse? {
        if (!tagsDao.isPersonVisible(personId, access)) return null
        val person = tagsDao.findPerson(personId) ?: return null
        val credits = tagsDao.findTitleCredits(personId)
        val titles = metadataDao.findPlayableTitles(credits.map(MetadataCredit::metadataId).distinct(), access)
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
                access = access,
                titles = movies.map(Metadata::id),
                shows = tvShows.map(Metadata::id),
            ),
        )
    }

    suspend fun findShowById(
        showId: MetadataId,
        access: ContentAccess,
        includeLinks: Boolean = false,
        includePlaybackStateForUser: UserId? = null,
    ): TvShowResponse? {
        val show = metadataDao.find(showId, access)?.takeIf { it.mediaType == MediaType.TV_SHOW } ?: return null
        // Most shows have specials on record, but few libraries have any of them.
        val seasons = metadataDao
            .findAllByParentIdAndType(showId, MediaType.TV_SEASON)
            .filter { it.index != 0 || hasPlayableEpisode(it.id, access) }
        val mediaLinks = if (includeLinks && seasons.isNotEmpty()) {
            val seasonIds = seasons.map(Metadata::id)
            mediaLinkDao.findByMetadataIds(seasonIds + show.id, access)
        } else {
            emptyList()
        }
        val episodeCounts = metadataDao.countEpisodesOfSeasons(showId)
        val upNext = includePlaybackStateForUser?.let { userId -> findUpNext(userId, access, showId) }
        val (cast, crew) = tagsDao.findCastAndCrewForMetadata(showId)
        val extras = extrasQueries.findExtras(show, access)
        return TvShowResponse(
            tvShow = show.toTvShowModel(),
            mediaLinks = mediaLinks,
            seasons = seasons.map { it.toTvSeasonModel(episodeCounts[it.id]) },
            genres = tagsDao.findGenresForMetadata(showId),
            companies = tagsDao.findCompaniesForMetadata(showId),
            cast = cast,
            crew = crew,
            playbackState = upNext?.playbackState,
            upNext = upNext,
            userStates = userMediaStateQueries.findStates(
                userId = includePlaybackStateForUser,
                access = access,
                titles = listOfNotNull(upNext?.episode?.id),
                shows = extras.related.tvShows.map(TvShow::id) + showId,
                seasons = seasons.map(Metadata::id),
            ),
            extras = extras,
            libraryId = mediaLinkDao.findLibraryId(showId, access),
            inWatchlist = includePlaybackStateForUser?.let { watchlistDao.contains(it, showId) },
            personalRating = includePlaybackStateForUser?.let { PersonalRating(ratingDao.find(it, showId)) },
            averageRating = ratingDao.findAverage(showId),
            hasLogo = showId in logoDao.findWithLogo(listOf(showId)),
            collections = collectionDao.findWithTitle(showId, access),
            bonusFiles = if (includeLinks) findBonusFiles(show, access) else emptyList(),
            isFollowing = includePlaybackStateForUser?.let { newEpisodesDao.isFollowing(it, showId) },
            nextAirDate = upcomingEpisodesDao.findNextAirDate(showId, access),
            orderSources = showOrderDao.findSources(showId),
        )
    }

    private suspend fun hasPlayableEpisode(
        seasonId: MetadataId,
        access: ContentAccess,
    ): Boolean {
        val episodeIds = metadataDao.findAllByParentIdAndType(seasonId, MediaType.TV_EPISODE).map(Metadata::id)
        return mediaLinkDao.findByMetadataIds(episodeIds, access).any { it.descriptor.isMediaFileLink() }
    }

    private suspend fun findUpNext(
        userId: UserId,
        access: ContentAccess,
        showId: MetadataId,
        seasonId: MetadataId? = null,
    ): UpNext? {
        val episodes = findEpisodesByShow(showId)
        val episodeIds = episodes.map(Episode::id)
        return findUpNext(
            episodes = episodes,
            mediaLinks = mediaLinkDao.findFilesToPlay(episodeIds, access, userId),
            playbackStates = playbackStatesDao.findByUserIdAndMetadataIds(userId, episodeIds, access),
            watchedAt = watchedMediaDao.findWatchedAt(userId, episodeIds),
            seasonId = seasonId,
        )
    }

    /** @param findExpected see [anystream.data.findNextUnseen]. */
    suspend fun findNextUnseen(
        userId: UserId,
        access: ContentAccess,
        showId: MetadataId,
        findExpected: suspend (List<Episode>) -> Set<MetadataId>,
    ): NextUnseen? {
        val episodes = findEpisodesByShow(showId)
        val episodeIds = episodes.map(Episode::id)
        return findNextUnseen(
            episodes = episodes,
            mediaLinks = mediaLinkDao.findFilesToPlay(episodeIds, access, userId),
            playbackStates = playbackStatesDao.findByUserIdAndMetadataIds(userId, episodeIds, access),
            watchedAt = watchedMediaDao.findWatchedAt(userId, episodeIds),
            findExpected = findExpected,
        )
    }

    suspend fun findSeasonById(
        seasonId: MetadataId,
        access: ContentAccess,
        includeLinks: Boolean = false,
        includePlaybackStateForUser: UserId? = null,
    ): SeasonResponse? {
        val seasonRecord = metadataDao.find(seasonId, access)?.takeIf { it.mediaType == MediaType.TV_SEASON } ?: return null
        // The season of an order that the show doesn't have now.
        val tvShowId = seasonRecord.parentId ?: return null
        val tvShowRecord = metadataDao.findByIdAndType(tvShowId, MediaType.TV_SHOW) ?: return null
        val episodeRecords = metadataDao.findAllByParentIdAndType(seasonId, MediaType.TV_EPISODE)
        val mediaLinks = if (includeLinks) {
            findFirstFiles(episodeRecords.map(Metadata::id) + tvShowId + seasonId, access, includePlaybackStateForUser)
        } else {
            emptyMap()
        }
        val episodeIds = episodeRecords.map(Metadata::id)
        val playbackStates = includePlaybackStateForUser
            ?.let { userId -> playbackStatesDao.findByUserIdAndMetadataIds(userId, episodeIds, access) }
            .orEmpty()
        val watchedEpisodeIds = includePlaybackStateForUser
            ?.let { userId -> watchedMediaDao.findWatchedAt(userId, episodeIds).keys }
            .orEmpty()
        val upNext = includePlaybackStateForUser?.let { userId -> findUpNext(userId, access, tvShowId, seasonId) }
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
                access = access,
                titles = (episodeIds + listOfNotNull(upNext?.episode?.id)).distinct(),
                shows = listOf(tvShowId),
                seasons = listOf(seasonId),
            ),
            orderSources = showOrderDao.findSources(tvShowId),
            libraryId = mediaLinkDao.findLibraryId(tvShowId, access),
        )
    }

    /** @param fileId the file to describe, by default the one that is played. */
    suspend fun findEpisodeById(
        episodeId: MetadataId,
        access: ContentAccess,
        includeLinks: Boolean = false,
        includePlaybackStateForUser: UserId? = null,
        fileId: MediaLinkId? = null,
    ): EpisodeResponse? {
        val episodeRecord = metadataDao.find(episodeId, access)?.takeIf { it.mediaType == MediaType.TV_EPISODE } ?: return null
        val showRecord = metadataDao.find(checkNotNull(episodeRecord.rootId)) ?: return null
        val mediaLinks = if (includeLinks) {
            mediaLinkDao.inPlayingOrder(mediaLinkDao.findByMetadataId(episodeId, access), includePlaybackStateForUser)
        } else {
            emptyList()
        }
        val playbackState = includePlaybackStateForUser?.let { userId ->
            playbackStatesDao.findByUserIdAndMetadataId(userId, episodeId, access)
        }
        val streamEncodings = mediaLinkDao.findStreamEncodings(mediaLinks.map(MediaLink::id))
        val (cast, crew) = tagsDao.findCastAndCrewForMetadata(listOf(showRecord.id, episodeId))
        val episode = episodeRecord.toTvEpisodeModel()
        val siblings = findEpisodesByShow(showRecord.id)
            .filter { (it.seasonNumber == 0) == (episode.seasonNumber == 0) }
            .sortedWith(EPISODE_ORDER)
        val siblingIds = siblings.map(Episode::id)
        val siblingLinks = mediaLinkDao.findFilesToPlay(siblingIds, access, includePlaybackStateForUser)
        val siblingStates = includePlaybackStateForUser
            ?.let { userId -> playbackStatesDao.findByUserIdAndMetadataIds(userId, siblingIds, access) }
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
                access = access,
                titles = listedEpisodes.map(Episode::id).distinct(),
                shows = listOf(showRecord.id),
            ),
            filePositions = findFilePositions(mediaLinks, streamEncodings, includePlaybackStateForUser),
            libraryId = mediaLinkDao.findLibraryId(showRecord.id, access),
        )
    }

    private suspend fun findFilePositions(
        files: List<MediaLink>,
        streamEncodings: Map<MediaLinkId, List<StreamEncoding>>,
        userId: UserId?,
    ): Map<MediaLinkId, PlaybackState> {
        if (userId == null) return emptyMap()
        val positions = playbackStatesDao.findByFile(userId, files.associate { it.id to streamEncodings[it.id].orEmpty().videoDuration() })
        // A file with several episodes has the position of its first one.
        return files.mapNotNull { file -> positions[file.id]?.let { file.id to it.copy(metadataId = file.metadataId!!) } }.toMap()
    }

    private suspend fun findBonusFiles(
        title: Metadata,
        access: ContentAccess,
    ): List<BonusFile> {
        // Nobody wants to watch samples.
        val files = mediaLinkDao.findExtras(title.id, access).filter { it.extraType != null && it.extraType != ExtraType.SAMPLE.name }
        val streamEncodings = mediaLinkDao.findStreamEncodings(files.map(MediaLink::id))
        return files
            .map { it.toBonusFile(title.title.orEmpty(), streamEncodings[it.id].orEmpty().videoDuration()) }
            .sortedWith(compareBy({ it.type ?: ExtraType.OTHER }, { it.title.lowercase() }))
    }

    /** The bonus file [file] and the movie or show it belongs to, null when the user can't see that. */
    suspend fun findBonusFile(
        file: MediaLink,
        access: ContentAccess,
    ): Pair<BonusFile, MediaLookupResponse>? {
        val title = file.rootMetadataId?.let { metadataDao.find(it) } ?: return null
        val response = findMediaById(title.id, access) ?: return null
        val runtime = mediaLinkDao.findStreamEncodings(file.id).videoDuration()
        return file.toBonusFile(title.title.orEmpty(), runtime) to response
    }

    /** What [userId] wants to watch, last added first. */
    suspend fun findWatchlist(
        userId: UserId,
        access: ContentAccess,
    ): List<WatchlistItem> {
        return watchlistDao.findTitles(userId, access).toItems(userId, access)
    }

    /** The movies and shows of [ids] that the user can play. */
    suspend fun findItems(
        userId: UserId,
        ids: Collection<MetadataId>,
        access: ContentAccess,
    ): List<WatchlistItem> =
        if (ids.isEmpty()) emptyList() else metadataDao.findPlayableTitles(ids.distinct(), access).toItems(userId, access)

    private suspend fun List<Metadata>.toItems(
        userId: UserId,
        access: ContentAccess,
    ): List<WatchlistItem> {
        val files = findFirstFiles(filter { it.mediaType == MediaType.MOVIE }.map(Metadata::id), access, userId)
        return map { title ->
            if (title.mediaType == MediaType.MOVIE) {
                WatchlistItem(movie = title.toMovieModel(), mediaLinkId = files[title.id]?.id)
            } else {
                WatchlistItem(tvShow = title.toTvShowModel())
            }
        }
    }

    /**
     * A title that matches [query], in the library with the id [libraryId] or in all of them.
     *
     * @param types only movies or shows.
     */
    suspend fun findRandomTitle(
        userId: UserId,
        types: List<MediaType>,
        libraryId: LibraryId?,
        access: ContentAccess,
        query: LibraryQuery,
    ): RandomTitle {
        val titles = types.flatMap { metadataDao.findLibraryTitles(it, libraryId, access, query, userId) }.shuffled()
        // Titles without a library can have no file.
        titles.asSequence().map(LibraryTitle::id).chunked(RANDOM_CANDIDATES).forEach { ids ->
            metadataDao.findPlayableTitles(ids, access).shuffled().forEach { title ->
                val file = if (title.mediaType == MediaType.TV_SHOW) {
                    findUpNext(userId, access, title.id)?.mediaLinkId
                } else {
                    findFirstFiles(listOf(title.id), access, userId)[title.id]?.id
                }
                if (file != null) return RandomTitle(title.id, file, title.title)
            }
        }
        return RandomTitle()
    }

    /** Null for an unknown playlist and the one of another user. */
    suspend fun findPlaylist(
        userId: UserId,
        playlistId: UserListId,
        access: ContentAccess,
    ): PlaylistResponse? {
        val playlist = playlistDao.find(userId, playlistId, access) ?: return null
        val items = playlistDao.findItems(playlistId, access)
        val ids = items.map(PlaylistItem::metadataId)
        val files = findFirstFiles(ids, access, userId)
        return PlaylistResponse(
            playlist = playlist,
            items = items.map { PlaylistItem(it.metadataId, it.title, it.episode, it.year, files[it.metadataId]?.id) },
            userStates = userMediaStateQueries.findStates(userId, access, titles = ids),
        )
    }

    /**
     * The regular episodes of a show that can be played, in an order that is always the same for a [seed]. Episodes that are
     * added later don't change the order of the others.
     *
     * @return null for anything else than a show that the user can see.
     */
    suspend fun findShuffledEpisodes(
        showId: MetadataId,
        seed: Int,
        access: ContentAccess,
        userId: UserId?,
    ): List<PlaylistItem>? {
        if (metadataDao.findType(showId, access) != MediaType.TV_SHOW) return null
        val items = playlistDao.findItemsOf(listOf(showId), access)
        val files = findFirstFiles(items.map(PlaylistItem::metadataId), access, userId)
        return items
            .sortedBy {
                Random(
                    seed.toLong() shl 32 or it.metadataId.value
                        .hashCode()
                        .toUInt()
                        .toLong(),
                ).nextLong()
            }.map { PlaylistItem(it.metadataId, it.title, it.episode, it.year, files[it.metadataId]?.id) }
    }

    /** What is played of each of the movies and episodes [ids] that has a file. */
    internal suspend fun findFirstFiles(
        ids: List<MetadataId>,
        access: ContentAccess,
        userId: UserId?,
    ): Map<MetadataId, MediaLink> =
        mediaLinkDao
            .findFilesToPlay(ids, access, userId)
            .distinctBy(MediaLink::metadataId)
            .associateBy { checkNotNull(it.metadataId) }

    suspend fun findRecentlyAddedMovies(
        limit: Int,
        access: ContentAccess,
        userId: UserId? = null,
    ): Map<Movie, MediaLink?> {
        val movies = metadataDao.findRecentlyAdded(MediaType.MOVIE, limit, access)
        val files = findFirstFiles(movies.map(Metadata::id), access, userId)
        return movies.associate { it.toMovieModel() to files[it.id] }
    }

    suspend fun findRecentlyAddedTv(
        limit: Int,
        access: ContentAccess,
    ): List<TvShow> {
        return metadataDao.findRecentlyAdded(MediaType.TV_SHOW, limit, access).map(Metadata::toTvShowModel)
    }

    private suspend fun findEpisodesByShow(showId: MetadataId): List<Episode> =
        metadataDao.findAllByRootIdAndType(showId, MediaType.TV_EPISODE).map(Metadata::toTvEpisodeModel)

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
}

private fun List<StreamEncoding>.videoDuration(): Duration? =
    firstNotNullOfOrNull {
        it.duration.takeIf { _ ->
            it.type ==
                StreamEncodingType.VIDEO
        }
    }
