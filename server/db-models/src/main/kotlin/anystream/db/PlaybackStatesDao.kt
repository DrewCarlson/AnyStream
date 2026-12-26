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
package anystream.db

import anystream.db.tables.records.PlaybackStateRecord
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MEDIA_LINK_EPISODE
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.PLAYBACK_STATE
import anystream.db.util.*
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.UserId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.selectOne
import kotlin.time.Duration

/** Television in Europe is 4% faster than the movies it shows. */
private const val RUNTIME_TOLERANCE = 0.05

@SingleIn(ServerScope::class)
@Inject
class PlaybackStatesDao(
    private val db: DSLContext,
) {
    suspend fun all(): List<PlaybackState> = db.selectFrom(PLAYBACK_STATE).awaitInto()

    /** The positions of a user in existing files that they can see, with the show they belong to, null for movies. */
    suspend fun findWithShowByUserId(
        userId: UserId,
        access: ContentAccess,
    ): List<Pair<PlaybackState, MetadataId?>> = db.findPositionsWithShow(userId, access)

    /** The latest position, a title can have one in each of its files. */
    suspend fun findByUserIdAndMetadataId(
        userId: UserId,
        metadataId: MetadataId,
        access: ContentAccess,
    ): PlaybackState? {
        return findByUserIdAndMetadataIds(userId, listOf(metadataId), access).maxByOrNull(PlaybackState::updatedAt)
    }

    /**
     * The positions in existing files that the user can see. The one in a file with several episodes is returned for each of the
     * [metadataIds] it contains.
     */
    suspend fun findByUserIdAndMetadataIds(
        userId: UserId,
        metadataIds: List<MetadataId>,
        access: ContentAccess,
    ): List<PlaybackState> {
        val states = db
            .select(PLAYBACK_STATE)
            .from(PLAYBACK_STATE)
            .where(
                PLAYBACK_STATE.USER_ID.eq(userId),
                PLAYBACK_STATE.METADATA_ID.`in`(metadataIds),
                hasPresentFile(access),
            ).awaitInto<PlaybackState>()
        val additional = db
            .select(PLAYBACK_STATE, MEDIA_LINK_EPISODE.METADATA_ID)
            .from(PLAYBACK_STATE)
            .join(MEDIA_LINK_EPISODE)
            .on(MEDIA_LINK_EPISODE.MEDIA_LINK_ID.eq(PLAYBACK_STATE.MEDIA_LINK_ID))
            .where(
                PLAYBACK_STATE.USER_ID.eq(userId),
                MEDIA_LINK_EPISODE.METADATA_ID.`in`(metadataIds),
                hasPresentFile(access),
            ).fetchAsync()
            .await()
            .map { (state, episodeId) -> state.intoType<PlaybackState>().copy(metadataId = episodeId!!) }
        return states + additional
    }

    /**
     * Where [userId] continues each of the files, by their ids. Versions of a title with the same edition share the
     * latest position, others are cut differently and only have their own.
     *
     * @param runtimes of the files. Those with an unknown one only have their own position.
     * @return positions that can be the ones of another file.
     */
    suspend fun findByFile(
        userId: UserId,
        runtimes: Map<MediaLinkId, Duration?>,
    ): Map<MediaLinkId, PlaybackState> {
        val version = MEDIA_LINK.`as`("version")
        val isSameVersion = version.EDITION
            .isNotDistinctFrom(MEDIA_LINK.EDITION)
            .and(version.VERSION_LABEL.isNotDistinctFrom(MEDIA_LINK.VERSION_LABEL))
            // The same moment is somewhere else in a file with other episodes.
            .andNotExists(
                selectOne()
                    .from(MEDIA_LINK_EPISODE)
                    .where(MEDIA_LINK_EPISODE.MEDIA_LINK_ID.`in`(version.ID, MEDIA_LINK.ID)),
            )
        return db
            .select(MEDIA_LINK.ID, PLAYBACK_STATE)
            .from(MEDIA_LINK)
            .join(version)
            .on(version.METADATA_ID.eq(MEDIA_LINK.METADATA_ID))
            .join(PLAYBACK_STATE)
            .on(PLAYBACK_STATE.MEDIA_LINK_ID.eq(version.ID))
            .where(
                MEDIA_LINK.ID.`in`(runtimes.keys),
                PLAYBACK_STATE.USER_ID.eq(userId),
                version.MISSING_SINCE.isNull,
                version.ID.eq(MEDIA_LINK.ID).or(isSameVersion),
            ).fetchAsync()
            .await()
            .map { (fileId, state) -> fileId!! to state.intoType<PlaybackState>() }
            .filter { (fileId, state) -> state.mediaLinkId == fileId || state.runtime.isAbout(runtimes[fileId]) }
            .groupBy({ (fileId) -> fileId }) { (_, state) -> state }
            .mapValues { (_, states) -> states.maxBy(PlaybackState::updatedAt) }
    }

    /** False for another cut whose name doesn't say so. */
    private fun Duration.isAbout(runtime: Duration?): Boolean =
        !isPositive() || (runtime != null && (this - runtime).absoluteValue <= this * RUNTIME_TOLERANCE)

    /** The positions of a user in these files. */
    suspend fun findByMediaLinkIds(
        userId: UserId,
        mediaLinkIds: List<MediaLinkId>,
    ): List<PlaybackState> =
        db
            .selectFrom(PLAYBACK_STATE)
            .where(PLAYBACK_STATE.USER_ID.eq(userId), PLAYBACK_STATE.MEDIA_LINK_ID.`in`(mediaLinkIds))
            .awaitInto()

    suspend fun fetchById(playbackStateId: PlaybackStateId): PlaybackState? {
        return db
            .select(PLAYBACK_STATE)
            .from(PLAYBACK_STATE)
            .where(PLAYBACK_STATE.ID.eq(playbackStateId))
            .awaitFirstOrNullInto()
    }

    suspend fun fetchByIds(ids: List<PlaybackStateId>): List<PlaybackState> {
        return db
            .select(PLAYBACK_STATE)
            .from(PLAYBACK_STATE)
            .where(PLAYBACK_STATE.ID.`in`(ids))
            .awaitInto()
    }

    suspend fun insert(playbackState: PlaybackState): Boolean {
        return db
            .insertInto(PLAYBACK_STATE)
            .set(PlaybackStateRecord(playbackState))
            .awaitFirstOrNull() == 1
    }
}

/** See [PlaybackStatesDao.findWithShowByUserId]. */
internal suspend fun DSLContext.findPositionsWithShow(
    userId: UserId,
    access: ContentAccess,
): List<Pair<PlaybackState, MetadataId?>> =
    select(PLAYBACK_STATE, METADATA.ROOT_ID)
        .from(PLAYBACK_STATE)
        .join(METADATA)
        .on(METADATA.ID.eq(PLAYBACK_STATE.METADATA_ID))
        .where(PLAYBACK_STATE.USER_ID.eq(userId), hasPresentFile(access))
        .fetchAsync()
        .await()
        .map { (state, showId) -> state.intoType<PlaybackState>() to showId }

internal fun hasPresentFile(access: ContentAccess): Condition =
    exists(selectOne().from(MEDIA_LINK).where(MEDIA_LINK.ID.eq(PLAYBACK_STATE.MEDIA_LINK_ID), isPresent(), access.allowsFile()))
