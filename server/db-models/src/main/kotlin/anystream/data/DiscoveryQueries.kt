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

import anystream.db.allowsTitle
import anystream.db.hasTitleFile
import anystream.db.playableTitleIds
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_GENRE
import anystream.db.tables.references.METADATA_RATING
import anystream.db.tables.references.PLAYBACK_STATE
import anystream.db.tables.references.TAG
import anystream.db.tables.references.WATCHED_MEDIA
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.Genre
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.UserId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.coalesce
import org.jooq.impl.DSL.countDistinct
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.field
import org.jooq.impl.DSL.max
import org.jooq.impl.DSL.name
import org.jooq.impl.DSL.select
import org.jooq.impl.DSL.selectCount
import org.jooq.impl.DSL.selectOne
import kotlin.time.Instant

/** As if everything had this many average votes, so that a single one doesn't lead to the top. */
private const val AVERAGE_VOTES = 100

/** Ratings are from 0 to 100. */
private const val AVERAGE_RATING = 60.0

/** Titles that a user could watch next, found with what is in the database. */
@SingleIn(ServerScope::class)
@Inject
class DiscoveryQueries(
    private val db: DSLContext,
) {
    private val extrasQueries = MediaExtrasQueries(db)

    /** Changes with everything that the user watches. */
    data class Activity(
        val watched: Int,
        val lastWatchedAt: Instant?,
        val positions: Int,
    )

    suspend fun findActivity(userId: UserId): Activity {
        val isWatchedByUser = WATCHED_MEDIA.USER_ID.eq(userId)
        val watched = field(selectCount().from(WATCHED_MEDIA).where(isWatchedByUser))
        val lastWatchedAt = field(select(max(WATCHED_MEDIA.WATCHED_AT)).from(WATCHED_MEDIA).where(isWatchedByUser))
        val positions = field(selectCount().from(PLAYBACK_STATE).where(PLAYBACK_STATE.USER_ID.eq(userId)))
        return db
            .select(watched, lastWatchedAt, positions)
            .fetchAsync()
            .await()
            .single()
            .let { Activity(it.value1(), it.value2(), it.value3()) }
    }

    /** The movies and shows that the user can play and watched something of, last watched first. */
    suspend fun findWatchedTitles(
        userId: UserId,
        access: ContentAccess,
        limit: Int,
    ): List<MetadataId> {
        val watched = METADATA.`as`("watched")
        val titleId = coalesce(watched.ROOT_ID, watched.ID)
        return db
            .select(METADATA.ID)
            .from(WATCHED_MEDIA)
            .join(watched)
            .on(watched.ID.eq(WATCHED_MEDIA.METADATA_ID))
            .join(METADATA)
            .on(METADATA.ID.eq(titleId))
            .where(WATCHED_MEDIA.USER_ID.eq(userId), hasTitleFile(access))
            .groupBy(METADATA.ID)
            .orderBy(max(WATCHED_MEDIA.WATCHED_AT).desc(), METADATA.ID)
            .limit(limit)
            .awaitInto()
    }

    /** Movies and shows with the same people or genres as [id] that the user hasn't started, most similar first. */
    suspend fun findSimilarTitles(
        id: MetadataId,
        userId: UserId,
        access: ContentAccess,
        limit: Int,
    ): List<MetadataId> = extrasQueries.findSimilar(id, isNew(userId, access), limit).map { it.id }

    /** Those of [ids] that the user can still see and hasn't started. */
    suspend fun findNew(
        ids: Collection<MetadataId>,
        userId: UserId,
        access: ContentAccess,
    ): Set<MetadataId> =
        db
            .select(METADATA.ID)
            .from(METADATA)
            .where(METADATA.ID.`in`(ids), isNew(userId, access))
            .awaitInto<MetadataId>()
            .toSet()

    /** The genres that the user watched most, or those with the most titles while they have watched nothing. */
    suspend fun findFavoriteGenres(
        userId: UserId,
        access: ContentAccess,
        limit: Int,
    ): List<Genre> {
        val watched = METADATA.`as`("watched")
        val watchedTitles = select(coalesce(watched.ROOT_ID, watched.ID))
            .from(WATCHED_MEDIA)
            .join(watched)
            .on(watched.ID.eq(WATCHED_MEDIA.METADATA_ID))
            .where(WATCHED_MEDIA.USER_ID.eq(userId))
        return findGenres(METADATA.ID.`in`(watchedTitles).and(access.allowsTitle()), limit)
            .ifEmpty { findGenres(METADATA.ID.`in`(playableTitleIds(access)), limit) }
    }

    private suspend fun findGenres(
        ofTitles: Condition,
        limit: Int,
    ): List<Genre> =
        db
            .select(TAG.ID, TAG.NAME, TAG.TMDB_ID)
            .from(METADATA)
            .join(METADATA_GENRE)
            .on(METADATA_GENRE.METADATA_ID.eq(METADATA.ID))
            .join(TAG)
            .on(TAG.ID.eq(METADATA_GENRE.GENRE_ID))
            // Albums have genres, too.
            .where(ofTitles, METADATA.MEDIA_TYPE.`in`(MediaType.MOVIE, MediaType.TV_SHOW))
            .groupBy(TAG.ID)
            .orderBy(countDistinct(METADATA.ID).desc(), TAG.NAME)
            .limit(limit)
            .fetchAsync()
            .await()
            .map { (id, name, tmdbId) -> Genre(id!!, name!!, tmdbId) }

    /** The movies and shows of [genre] that the user hasn't started, best rated first. */
    suspend fun findBestRatedTitles(
        genre: Genre,
        userId: UserId,
        access: ContentAccess,
        limit: Int,
    ): List<MetadataId> {
        val votes = coalesce(METADATA_RATING.VOTES, 0)
        val rating = METADATA.TMDB_RATING
            .cast(Double::class.java)
            .times(votes)
            .plus(AVERAGE_RATING * AVERAGE_VOTES)
            .div(votes.plus(AVERAGE_VOTES))
        return db
            .select(METADATA.ID)
            .from(METADATA_GENRE)
            .join(METADATA)
            .on(METADATA.ID.eq(METADATA_GENRE.METADATA_ID))
            .leftJoin(METADATA_RATING)
            .on(METADATA_RATING.METADATA_ID.eq(METADATA.ID), METADATA_RATING.SOURCE.eq("tmdb"))
            .where(METADATA_GENRE.GENRE_ID.eq(genre.id), METADATA.TMDB_RATING.gt(0), isNew(userId, access))
            .groupBy(METADATA.ID)
            .orderBy(rating.desc(), METADATA.TMDB_RATING.desc(), METADATA.ID)
            .limit(limit)
            .awaitInto()
    }

    /** Shows with watched and unwatched episodes, last watched first. */
    suspend fun findUnfinishedShows(
        userId: UserId,
        access: ContentAccess,
        limit: Int,
    ): List<MetadataId> {
        val episode = METADATA.`as`("episode")
        val started = name("started").`as`(
            select(METADATA.ROOT_ID.`as`("show_id"), max(WATCHED_MEDIA.WATCHED_AT).`as`("at"))
                .from(WATCHED_MEDIA)
                .join(METADATA)
                .on(METADATA.ID.eq(WATCHED_MEDIA.METADATA_ID))
                .where(WATCHED_MEDIA.USER_ID.eq(userId), METADATA.isRegularEpisode())
                .groupBy(METADATA.ROOT_ID),
        )
        val showId = started.field("show_id", METADATA.ID.dataType)!!
        val isUnwatched = episode.ID.notIn(
            select(WATCHED_MEDIA.METADATA_ID).from(WATCHED_MEDIA).where(WATCHED_MEDIA.USER_ID.eq(userId)),
        )
        return db
            .with(started)
            .select(showId)
            .from(started)
            .where(
                exists(
                    selectOne()
                        .from(episode)
                        .where(episode.ROOT_ID.eq(showId), episode.isRegularEpisode(), isUnwatched, hasFile(episode.ID, access)),
                ),
            ).orderBy(started.field("at", WATCHED_MEDIA.WATCHED_AT.dataType)!!.desc(), showId)
            .limit(limit)
            .awaitInto()
    }

    /** The user hasn't started the movie or show and can play it. */
    private fun isNew(
        userId: UserId,
        access: ContentAccess,
    ): Condition {
        val started = METADATA.`as`("started")
        val titleId = coalesce(started.ROOT_ID, started.ID)
        return METADATA.MEDIA_TYPE
            .`in`(MediaType.MOVIE, MediaType.TV_SHOW)
            .and(hasTitleFile(access))
            .and(
                METADATA.ID.notIn(
                    select(titleId)
                        .from(WATCHED_MEDIA)
                        .join(started)
                        .on(started.ID.eq(WATCHED_MEDIA.METADATA_ID))
                        .where(WATCHED_MEDIA.USER_ID.eq(userId)),
                ),
            ).and(
                METADATA.ID.notIn(
                    select(titleId)
                        .from(PLAYBACK_STATE)
                        .join(started)
                        .on(started.ID.eq(PLAYBACK_STATE.METADATA_ID))
                        .where(PLAYBACK_STATE.USER_ID.eq(userId)),
                ),
            )
    }
}
