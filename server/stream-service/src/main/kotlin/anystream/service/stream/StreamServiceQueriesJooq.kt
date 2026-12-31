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
package anystream.service.stream

import anystream.db.AudiobookDao
import anystream.db.MarkerDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.PlaybackStatesDao
import anystream.db.PreparedVersionDao
import anystream.db.SettingsDao
import anystream.db.TitleSearchDao
import anystream.db.TitleTracks
import anystream.db.TrackPreferencesDao
import anystream.db.UserAccessDao
import anystream.db.UserDao
import anystream.db.UserLimitsDao
import anystream.db.WatchedMediaDao
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.PLAYBACK_STATE
import anystream.db.util.awaitFirstOrNull
import anystream.db.util.awaitFirstOrNullInto
import anystream.di.ServerScope
import anystream.models.*
import anystream.models.TrackPreferences
import anystream.service.stream.prepared.PreparedVersionFiles
import anystream.service.stream.subtitle.SubtitleStore
import anystream.service.stream.viewing.ViewingTimes
import anystream.settings.ServerSettings
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.future.await
import org.jooq.DSLContext
import org.jooq.exception.DataAccessException
import org.slf4j.LoggerFactory
import java.nio.file.Path
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

@SingleIn(ServerScope::class)
@ContributesBinding(
    scope = ServerScope::class,
    binding = binding<StreamServiceQueries>(),
)
@Inject
class StreamServiceQueriesJooq(
    private val db: DSLContext,
    private val userDao: UserDao,
    private val playbackStatesDao: PlaybackStatesDao,
    private val watchedMediaDao: WatchedMediaDao,
    private val metadataDao: MetadataDao,
    private val mediaLinkDao: MediaLinkDao,
    private val markerDao: MarkerDao,
    private val trackPreferencesDao: TrackPreferencesDao,
    private val titleSearchDao: TitleSearchDao,
    private val settingsDao: SettingsDao,
    private val userAccessDao: UserAccessDao,
    private val userLimitsDao: UserLimitsDao,
    private val subtitleStore: SubtitleStore,
    private val preparedVersionDao: PreparedVersionDao,
    private val preparedVersionFiles: PreparedVersionFiles,
    private val audiobookDao: AudiobookDao,
    private val viewingTimes: ViewingTimes,
    private val preRollVideos: PreRollVideos,
) : StreamServiceQueries {
    private val logger = LoggerFactory.getLogger(this::class.java)

    override suspend fun fetchUsersByIds(ids: List<UserId>): List<User> {
        if (ids.isEmpty()) return emptyList()
        return userDao.fetchUsers(ids)
    }

    override suspend fun fetchMovieById(id: MetadataId): Movie? {
        return metadataDao.findByIdAndType(id, MediaType.MOVIE)?.toMovieModel()
    }

    override suspend fun fetchShowById(id: MetadataId): TvShow? {
        return metadataDao.findByIdAndType(id, MediaType.TV_SHOW)?.toTvShowModel()
    }

    override suspend fun fetchAudioTitle(id: MetadataId): AudioTitle? {
        val title = metadataDao.find(id) ?: return null
        if (title.mediaType == MediaType.AUDIOBOOK) {
            val book = audiobookDao.findByIds(listOf(id), ContentAccess.All, userId = null).firstOrNull()
            return AudioTitle(title.title.orEmpty(), book?.authors?.joinToString()?.ifEmpty { null }, id)
        }
        val album = title.parentId?.let { metadataDao.find(it) }
        val artist = title.originalTitle ?: album?.parentId?.let { metadataDao.find(it) }?.title
        return AudioTitle(title.title.orEmpty(), artist, album?.id)
    }

    override suspend fun fetchEpisodeById(id: MetadataId): Pair<Episode, TvShow>? {
        return try {
            val episodeAlias = METADATA.`as`("episode")
            val showAlias = METADATA.`as`("show")
            val records = db
                .select()
                .from(episodeAlias)
                .join(showAlias)
                .on(episodeAlias.ROOT_ID.eq(showAlias.ID))
                .where(
                    episodeAlias.ID.eq(id),
                    episodeAlias.MEDIA_TYPE.eq(MediaType.TV_EPISODE),
                    showAlias.MEDIA_TYPE.eq(MediaType.TV_SHOW),
                ).fetchAsync()
                .await()

            val episode = records.into(episodeAlias).into(Metadata::class.java).firstOrNull() ?: return null
            val show = records.into(showAlias).into(Metadata::class.java).first()

            Pair(
                episode.toTvEpisodeModel(),
                show.toTvShowModel(),
            )
        } catch (e: Throwable) {
            logger.error("Failed to load Movie id='$id'", e)
            null
        }
    }

    override suspend fun fetchAccess(
        userId: UserId,
        permissions: Set<Permission>,
    ): ContentAccess = userAccessDao.findAccess(userId, permissions)

    override suspend fun fetchMediaLink(
        mediaLinkId: MediaLinkId,
        access: ContentAccess,
    ): MediaLink? {
        return mediaLinkDao.findById(mediaLinkId, access) ?: preRollVideos.find(mediaLinkId)
    }

    override suspend fun fetchTitleIds(mediaLinkId: MediaLinkId): List<MetadataId> {
        val titleId = mediaLinkDao.findById(mediaLinkId)?.metadataId ?: return emptyList()
        return listOf(titleId) + mediaLinkDao.findAdditionalEpisodeIds(mediaLinkId)
    }

    override suspend fun fetchRelatedFiles(
        mediaLink: MediaLink,
        access: ContentAccess,
    ): List<MediaLink> = fetchAllRelatedFiles(listOf(mediaLink), access).getValue(mediaLink.id)

    override suspend fun fetchAllRelatedFiles(
        mediaLinks: List<MediaLink>,
        access: ContentAccess,
    ): Map<MediaLinkId, List<MediaLink>> {
        val titleIds = mediaLinks.mapNotNull { it.metadataId }.distinct()
        val rootIds = mediaLinks.filter { it.metadataId == null }.mapNotNull { it.rootMetadataId }.distinct()
        val files = mediaLinkDao.findByMetadataIds(titleIds, access).groupBy { it.metadataId }
        val extras = if (rootIds.isEmpty()) emptyMap() else mediaLinkDao.findExtras(rootIds, access).groupBy { it.rootMetadataId }
        return mediaLinks.associate { link ->
            link.id to (if (link.metadataId != null) files[link.metadataId] else extras[link.rootMetadataId]).orEmpty()
        }
    }

    override suspend fun fetchMediaLinksById(
        mediaLinkIds: List<MediaLinkId>,
        access: ContentAccess,
    ): List<MediaLink> = mediaLinkDao.findByIds(mediaLinkIds, access)

    override suspend fun fetchDownloadedSubtitles(mediaLinkId: MediaLinkId): Map<SubtitleTrack, Path> =
        subtitleStore.findTracks(mediaLinkId)

    override suspend fun fetchDownloadedSubtitles(mediaLinkIds: Collection<MediaLinkId>): Map<MediaLinkId, Map<SubtitleTrack, Path>> =
        subtitleStore.findTracks(mediaLinkIds)

    override suspend fun fetchDetectedMarkers(
        mediaLinkId: MediaLinkId,
        fileVersion: String,
    ): List<MediaMarker> {
        return markerDao.findMarkers(mediaLinkId, fileVersion)
    }

    override suspend fun fetchDetectedMarkers(fileVersions: Map<MediaLinkId, String>): Map<MediaLinkId, List<MediaMarker>> =
        markerDao.findMarkers(fileVersions)

    override suspend fun fetchPreparedFiles(
        mediaLinkId: MediaLinkId,
        fileVersion: String,
    ): Map<Path, VideoQuality> = preparedVersionDao.findReady(mediaLinkId, fileVersion).mapKeys { (id) -> preparedVersionFiles.find(id) }

    override suspend fun fetchTrackPreferences(userId: UserId): TrackPreferences {
        return trackPreferencesDao.find(userId)
    }

    override suspend fun fetchOriginalLanguage(titleId: MetadataId): String? = titleSearchDao.findOriginalLanguage(titleId)

    override suspend fun fetchTitleTracks(
        userId: UserId,
        titleId: MetadataId,
    ): TitleTracks {
        return trackPreferencesDao.findTitleTracks(userId, titleId)
    }

    override suspend fun saveTitleTracks(
        userId: UserId,
        titleId: MetadataId,
        tracks: TitleTracks,
    ) {
        try {
            trackPreferencesDao.saveTitleTracks(userId, titleId, tracks)
        } catch (e: DataAccessException) {
            // The title can be removed while it is played.
            logger.error("Failed to remember the tracks of title '$titleId'", e)
        }
    }

    override suspend fun fetchLimits(
        userId: UserId,
        isAtHome: Boolean,
    ): StreamLimits {
        val remoteBitrate = if (isAtHome) {
            null
        } else {
            settingsDao
                .get(ServerSettings.RemoteBandwidth)
                .takeIf {
                    it > 0
                }?.let { (it * 1_000_000).roundToInt() }
        }
        val accountId = userLimitsDao.fetchAccountId(userId)
        return StreamLimits(accountId, userLimitsDao.fetch(accountId), remoteBitrate, viewingTimes.find(userId)?.message)
    }

    override suspend fun fetchMaxVideoEncodings(): Int = settingsDao.get(ServerSettings.MaxTranscodes)

    override suspend fun fetchPlaybackState(
        mediaLinkId: MediaLinkId,
        userId: UserId,
    ): PlaybackState? {
        return try {
            db
                .selectFrom(PLAYBACK_STATE)
                .where(
                    PLAYBACK_STATE.USER_ID.eq(userId),
                    PLAYBACK_STATE.MEDIA_LINK_ID.eq(mediaLinkId),
                ).awaitFirstOrNullInto()
        } catch (e: Throwable) {
            logger.error("Failed to load PlaybackState, mediaLinkId='$mediaLinkId' userId='$userId'", e)
            null
        }
    }

    override suspend fun fetchLatestPosition(
        mediaLinkId: MediaLinkId,
        userId: UserId,
        runtime: Duration,
    ): PlaybackState? = playbackStatesDao.findByFile(userId, mapOf(mediaLinkId to runtime))[mediaLinkId]

    override suspend fun fetchPlaybackStates(): List<PlaybackState> = playbackStatesDao.all()

    override suspend fun fetchPlaybackStates(
        userId: UserId,
        mediaLinkIds: List<MediaLinkId>,
    ): List<PlaybackState> = playbackStatesDao.findByMediaLinkIds(userId, mediaLinkIds)

    override suspend fun insertPlaybackState(playbackState: PlaybackState): Boolean {
        return playbackStatesDao.insert(playbackState)
    }

    override suspend fun updatePlaybackState(
        stateId: PlaybackStateId,
        position: Duration,
        updatedAt: Instant,
    ): Boolean =
        db
            .update(PLAYBACK_STATE)
            .set(PLAYBACK_STATE.POSITION, position)
            .set(PLAYBACK_STATE.UPDATED_AT, updatedAt)
            .where(PLAYBACK_STATE.ID.eq(stateId))
            .awaitFirstOrNull() == 1

    override suspend fun fetchAudiobookPosition(
        mediaLinkId: MediaLinkId,
        userId: UserId,
    ): Duration? = audiobookDao.findPosition(userId, mediaLinkId)

    override suspend fun saveAudiobookPosition(
        mediaLinkId: MediaLinkId,
        userId: UserId,
        position: Duration,
        startsBook: Boolean,
    ): Boolean =
        try {
            audiobookDao.savePosition(userId, mediaLinkId, position, startsBook)
        } catch (e: DataAccessException) {
            // The next position tries it again.
            logger.error("Failed to store the position in the audiobook with file '$mediaLinkId'", e)
            false
        }

    override suspend fun insertAudiobookListen(
        userId: UserId,
        bookId: MetadataId,
        startedAt: Instant,
        endedAt: Instant,
        listened: Duration,
        device: String?,
        client: String?,
    ): Int? = audiobookDao.insertListen(userId, bookId, startedAt, endedAt, listened, device, client)

    override suspend fun hasAudiobookListen(id: Int): Boolean = audiobookDao.hasListen(id)

    override suspend fun updateAudiobookListen(
        id: Int,
        endedAt: Instant,
        listened: Duration,
    ): Boolean = audiobookDao.updateListen(id, endedAt, listened)

    override suspend fun saveOfflineAudiobookPosition(
        mediaLinkId: MediaLinkId,
        userId: UserId,
        position: Duration,
        startsBook: Boolean,
        playedAt: Instant,
    ) = audiobookDao.saveOfflinePosition(userId, mediaLinkId, position, startsBook, playedAt)

    override suspend fun fetchLastDecision(
        userId: UserId,
        titleIds: List<MetadataId>,
    ): Instant? = watchedMediaDao.findLastDecision(userId, titleIds)

    override suspend fun completePlayback(playbackState: PlaybackState): Boolean {
        return try {
            // The player may have been left open long after the end.
            val titleIds = listOf(playbackState.metadataId) + mediaLinkDao.findAdditionalEpisodeIds(playbackState.mediaLinkId)
            titleIds.forEach { watchedMediaDao.markWatched(playbackState.userId, it, playbackState.updatedAt) }
            db
                .deleteFrom(PLAYBACK_STATE)
                .where(
                    PLAYBACK_STATE.ID
                        .eq(playbackState.id)
                        // Older positions in other files of the title.
                        .or(
                            PLAYBACK_STATE.USER_ID
                                .eq(playbackState.userId)
                                .and(PLAYBACK_STATE.METADATA_ID.`in`(titleIds))
                                .and(PLAYBACK_STATE.UPDATED_AT.le(playbackState.updatedAt)),
                        ),
                ).awaitFirstOrNull()
            true
        } catch (e: DataAccessException) {
            logger.error("Failed to complete playback, id='${playbackState.id}'", e)
            false
        }
    }
}
