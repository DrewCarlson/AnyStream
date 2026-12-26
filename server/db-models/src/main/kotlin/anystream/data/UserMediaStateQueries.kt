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
package anystream.data

import anystream.db.MetadataDao
import anystream.db.PLAYABLE_DESCRIPTORS
import anystream.db.PlaybackStatesDao
import anystream.db.WatchedMediaDao
import anystream.db.allowsFile
import anystream.db.hasPresentFile
import anystream.db.isPresent
import anystream.db.tables.MetadataTable
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MEDIA_LINK_EPISODE
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.PLAYBACK_STATE
import anystream.db.tables.references.READING_STATE
import anystream.db.tables.references.WATCHED_MEDIA
import anystream.db.util.awaitInto
import anystream.db.util.intoType
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.PlaybackState
import anystream.models.UserId
import anystream.models.UserMediaState
import anystream.models.completedPercent
import anystream.models.isComplete
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.impl.DSL.count
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.selectOne
import kotlin.time.Clock

/** The title has a file to play that the user can see. */
internal fun hasFile(
    metadataId: Field<MetadataId?>,
    access: ContentAccess,
): Condition =
    exists(
        selectOne()
            .from(MEDIA_LINK)
            .where(
                MEDIA_LINK.METADATA_ID.eq(metadataId),
                MEDIA_LINK.DESCRIPTOR.`in`(PLAYABLE_DESCRIPTORS),
                isPresent(),
                access.allowsFile(),
            ),
    ).orExists(
        selectOne()
            .from(MEDIA_LINK_EPISODE)
            .join(MEDIA_LINK)
            .on(MEDIA_LINK.ID.eq(MEDIA_LINK_EPISODE.MEDIA_LINK_ID))
            .where(MEDIA_LINK_EPISODE.METADATA_ID.eq(metadataId), isPresent(), access.allowsFile()),
    )

internal fun MetadataTable.isRegularEpisode(): Condition = MEDIA_TYPE.eq(MediaType.TV_EPISODE).and(PARENT_INDEX.ne(0))

/**
 * Restricts a query of [METADATA] to the movies, shows or books that [userId] has watched or read, or to all others.
 * It matches [UserMediaState.isWatched].
 */
internal fun isWatched(
    userId: UserId,
    type: MediaType,
    isWatched: Boolean,
    access: ContentAccess,
): Condition {
    val condition = if (type == MediaType.BOOK) {
        hasReadingState(userId, isFinished = true)
    } else if (type == MediaType.TV_SHOW) {
        val episode = METADATA.`as`("episode")
        val episodes = episode.ROOT_ID
            .eq(METADATA.ID)
            .and(episode.isRegularEpisode())
            .and(hasFile(episode.ID, access))
        exists(selectOne().from(episode).where(episodes))
            .andNotExists(selectOne().from(episode).where(episodes.andNot(isMarked(userId, episode.ID))))
    } else {
        isMarked(userId, METADATA.ID)
    }
    return if (isWatched) condition else condition.not()
}

internal fun hasReadingState(
    userId: UserId,
    isFinished: Boolean,
): Condition =
    exists(
        selectOne()
            .from(READING_STATE)
            .where(
                READING_STATE.USER_ID.eq(userId),
                READING_STATE.METADATA_ID.eq(METADATA.ID),
                READING_STATE.IS_FINISHED.eq(isFinished),
            ),
    )

internal fun isMarked(
    userId: UserId,
    metadataId: Field<MetadataId?>,
): Condition =
    exists(
        selectOne()
            .from(WATCHED_MEDIA)
            .where(WATCHED_MEDIA.USER_ID.eq(userId), WATCHED_MEDIA.METADATA_ID.eq(metadataId)),
    )

/** What one user has watched of the titles in a response. */
@SingleIn(ServerScope::class)
@Inject
class UserMediaStateQueries(
    private val db: DSLContext,
    private val metadataDao: MetadataDao,
    private val playbackStatesDao: PlaybackStatesDao,
    private val watchedMediaDao: WatchedMediaDao,
) {
    /**
     * A state for every id, nothing without a user.
     *
     * @param titles movies and episodes.
     */
    suspend fun findStates(
        userId: UserId?,
        access: ContentAccess,
        titles: List<MetadataId> = emptyList(),
        shows: List<MetadataId> = emptyList(),
        seasons: List<MetadataId> = emptyList(),
    ): Map<MetadataId, UserMediaState> {
        if (userId == null) return emptyMap()
        return findTitleStates(userId, titles, access) +
            findEpisodeCounts(userId, METADATA.ROOT_ID, shows, access) +
            findEpisodeCounts(userId, METADATA.PARENT_ID, seasons, access)
    }

    private suspend fun findTitleStates(
        userId: UserId,
        ids: List<MetadataId>,
        access: ContentAccess,
    ): Map<MetadataId, UserMediaState> {
        if (ids.isEmpty()) return emptyMap()
        val watchedAt = watchedMediaDao.findWatchedAt(userId, ids)
        val positions = playbackStatesDao.findByUserIdAndMetadataIds(userId, ids, access).latestByTitle()
        return ids.associateWith { id ->
            val position = positions[id]?.takeUnless(PlaybackState::isComplete)
            val hasRuntime = position?.runtime?.isPositive() == true
            UserMediaState(
                watchedAt = watchedAt[id],
                progress = position?.completedPercent?.takeIf { hasRuntime },
                isPartlyWatched = position != null && !hasRuntime,
            )
        }
    }

    /**
     * @param parent refers to the shows or seasons with the [ids]. SQLite reads every episode when both are
     * searched at once.
     */
    private suspend fun findEpisodeCounts(
        userId: UserId,
        parent: Field<MetadataId?>,
        ids: List<MetadataId>,
        access: ContentAccess,
    ): Map<MetadataId, UserMediaState> {
        if (ids.isEmpty()) return emptyMap()
        val counts = db
            .select(parent, count(), count(WATCHED_MEDIA.METADATA_ID))
            .from(METADATA)
            .leftJoin(WATCHED_MEDIA)
            .on(WATCHED_MEDIA.METADATA_ID.eq(METADATA.ID), WATCHED_MEDIA.USER_ID.eq(userId))
            .where(
                parent.`in`(ids),
                if (parent == METADATA.ROOT_ID) METADATA.isRegularEpisode() else METADATA.MEDIA_TYPE.eq(MediaType.TV_EPISODE),
                hasFile(METADATA.ID, access),
            ).groupBy(parent)
            .fetchAsync()
            .await()
            .associate { (id, episodes, watched) -> id to (episodes to watched) }
        val startedIds = findWithStartedEpisode(userId, parent, ids, access)
        return ids.associateWith { id ->
            val (episodes, watched) = counts[id] ?: return@associateWith UserMediaState()
            UserMediaState(
                unwatchedCount = episodes - watched,
                isPartlyWatched = watched in 1..<episodes || id in startedIds,
            )
        }
    }

    /** Those of the shows or seasons with an episode that can be continued. */
    private suspend fun findWithStartedEpisode(
        userId: UserId,
        parent: Field<MetadataId?>,
        ids: List<MetadataId>,
        access: ContentAccess,
    ): Set<MetadataId> {
        val episode = METADATA.`as`("episode")
        val parentId = checkNotNull(episode.field(parent))
        val positions = db
            .select(PLAYBACK_STATE, parentId)
            .from(PLAYBACK_STATE)
            .join(episode)
            .on(episode.ID.eq(PLAYBACK_STATE.METADATA_ID))
            .where(
                PLAYBACK_STATE.USER_ID.eq(userId),
                parentId.`in`(ids),
                if (parent == METADATA.ROOT_ID) episode.isRegularEpisode() else episode.MEDIA_TYPE.eq(MediaType.TV_EPISODE),
                hasPresentFile(access),
            ).fetchAsync()
            .await()
            .map { (state, id) -> state.intoType<PlaybackState>() to id }
        val latestIds = positions
            .map { (state, _) -> state }
            .latestByTitle()
            .values
            .filterNot(PlaybackState::isComplete)
            .mapTo(mutableSetOf(), PlaybackState::id)
        return positions.filter { (state, _) -> state.id in latestIds }.mapNotNullTo(mutableSetOf()) { (_, id) -> id }
    }

    /** The episodes of a season or show, or the movie or episode itself. Null for an id that the user doesn't know. */
    suspend fun findTitles(
        metadataId: MetadataId,
        access: ContentAccess,
        includeSpecials: Boolean,
        includeUnreleased: Boolean = true,
    ): MarkableTitles? {
        val type = metadataDao.findType(metadataId, access) ?: return null
        val parent = when (type) {
            MediaType.TV_SHOW -> METADATA.ROOT_ID.eq(metadataId)
            MediaType.TV_SEASON -> METADATA.PARENT_ID.eq(metadataId)
            MediaType.MUSIC_ARTIST, MediaType.MUSIC_ALBUM, MediaType.MUSIC_TRACK, MediaType.AUDIOBOOK, MediaType.BOOK -> return null
            else -> return MarkableTitles(type, listOf(metadataId))
        }
        val conditions = listOfNotNull(
            parent,
            METADATA.MEDIA_TYPE.eq(MediaType.TV_EPISODE),
            METADATA.PARENT_INDEX.ne(0).takeIf { type == MediaType.TV_SHOW && !includeSpecials },
            isReleased(access).takeIf { !includeUnreleased },
        )
        val episodeIds = db
            .select(METADATA.ID)
            .from(METADATA)
            .where(conditions)
            .awaitInto<MetadataId>()
        return MarkableTitles(type, episodeIds)
    }

    /**
     * The released episodes of a show before [episodeId]. Specials are only before other specials.
     *
     * @return null for anything else than an episode that the user can see.
     */
    suspend fun findPreviousEpisodes(
        episodeId: MetadataId,
        access: ContentAccess,
    ): List<MetadataId>? {
        val episode = metadataDao.find(episodeId, access)?.takeIf { it.mediaType == MediaType.TV_EPISODE } ?: return null
        val showId = episode.rootId ?: return null
        val season = episode.parentIndex ?: return null
        val number = episode.index ?: return null
        val isEarlierInSeason = METADATA.PARENT_INDEX.eq(season).and(METADATA.INDEX.lt(number))
        return db
            .select(METADATA.ID)
            .from(METADATA)
            .where(
                METADATA.ROOT_ID.eq(showId),
                METADATA.MEDIA_TYPE.eq(MediaType.TV_EPISODE),
                if (season == 0) isEarlierInSeason else isEarlierInSeason.or(METADATA.PARENT_INDEX.between(1, season - 1)),
                isReleased(access),
            ).awaitInto<MetadataId>()
    }

    private fun isReleased(access: ContentAccess): Condition =
        METADATA.FIRST_AVAILABLE_AT.le(Clock.System.now()).or(hasFile(METADATA.ID, access))
}

/** The movies or [episodes][ids] that something of the [type] stands for. */
class MarkableTitles(
    val type: MediaType,
    val ids: List<MetadataId>,
)

internal fun List<PlaybackState>.latestByTitle(): Map<MetadataId, PlaybackState> =
    groupBy(PlaybackState::metadataId).mapValues { (_, states) -> states.maxBy(PlaybackState::updatedAt) }
