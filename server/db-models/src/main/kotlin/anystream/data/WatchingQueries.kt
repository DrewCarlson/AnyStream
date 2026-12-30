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

import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.PlaybackStatesDao
import anystream.db.pojos.*
import anystream.db.tables.references.HIDDEN_NEXT_UP
import anystream.db.tables.references.MEDIA_LINK_EPISODE
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.PLAYBACK_STATE
import anystream.db.tables.references.WATCHED_MEDIA
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.*
import anystream.models.api.CurrentlyWatching
import anystream.models.api.NextUp
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import org.jooq.DSLContext
import org.jooq.impl.DSL.name
import org.jooq.impl.DSL.row
import org.jooq.impl.DSL.rowNumber
import org.jooq.impl.DSL.select
import kotlin.time.Instant

/** What a user can continue with, among the titles that they can see. */
@SingleIn(ServerScope::class)
@Inject
class WatchingQueries(
    private val db: DSLContext,
    private val metadataDao: MetadataDao,
    private val mediaLinkDao: MediaLinkDao,
    private val playbackStatesDao: PlaybackStatesDao,
) {
    class Watching(
        val currentlyWatching: CurrentlyWatching,
        /** None of the shows in [currentlyWatching]. */
        val nextUp: List<NextUp>,
    )

    suspend fun findWatching(
        userId: UserId,
        access: ContentAccess,
        watchingLimit: Int,
        nextUpLimit: Int,
    ): Watching {
        val positions = playbackStatesDao.findWithShowByUserId(userId, access)
        val showIds = positions.associate { (state, showId) -> state.metadataId to showId }
        val (finished, inProgress) = positions
            .map { (state, _) -> state }
            .latestByTitle()
            .values
            .partition(PlaybackState::isComplete)
        val overtaken = findOvertaken(userId, finished.map(PlaybackState::id), inProgress.map(PlaybackState::id))
        val current = inProgress.filter { it.id !in overtaken }
        val watching = current
            .sortedByDescending(PlaybackState::updatedAt)
            .distinctBy { showIds[it.metadataId] ?: it.metadataId }
            .take(watchingLimit)
        val nextEpisodes = if (nextUpLimit == 0) {
            emptyList()
        } else {
            findNextEpisodes(
                userId = userId,
                access = access,
                finished = finished.map(PlaybackState::id),
                excludedShows = current.mapNotNull { showIds[it.metadataId] }.distinct(),
                limit = nextUpLimit,
            )
        }
        val nextEpisodeIds = nextEpisodes.map { (id, _) -> id }

        val titles = metadataDao
            .findAllByIds(watching.map(PlaybackState::metadataId) + nextEpisodeIds)
            .associateBy(Metadata::id)
        val parents = metadataDao
            .findAllByIds(titles.values.flatMap { listOfNotNull(it.rootId, it.parentId) }.distinct())
            .associateBy(Metadata::id)

        fun episodeAndShow(id: MetadataId): Pair<Episode, TvShow>? {
            val episode = titles[id]?.takeIf { it.mediaType == MediaType.TV_EPISODE } ?: return null
            val show = parents[episode.rootId] ?: return null
            return episode.toTvEpisodeModel() to show.toTvShowModel()
        }

        val movies = watching.mapNotNull { state ->
            val movie = titles[state.metadataId]?.takeIf { it.mediaType == MediaType.MOVIE }
            movie?.let { state.id to it.toMovieModel() }
        }
        val episodes = watching.mapNotNull { state -> episodeAndShow(state.metadataId)?.let { state.id to it } }
        val playableLinks = mediaLinkDao.findFilesToPlay(nextEpisodeIds, access, userId)
        return Watching(
            currentlyWatching = CurrentlyWatching(
                playbackStates = watching,
                movies = movies.toMap(),
                tvShows = episodes.toMap(),
                tvSeasons = episodes
                    .mapNotNull { (_, episode) -> parents[episode.first.seasonId] }
                    .distinct()
                    .map { it.toTvSeasonModel() },
            ),
            nextUp = nextEpisodes.mapNotNull { (id, watchedAt) ->
                val (episode, show) = episodeAndShow(id) ?: return@mapNotNull null
                findPlayable(listOf(episode), playableLinks, emptyList())?.let { NextUp(show, it, watchedAt) }
            },
        )
    }

    /** Those of the positions [inProgress] since which a later episode of the show was watched. */
    private suspend fun findOvertaken(
        userId: UserId,
        finished: List<PlaybackStateId>,
        inProgress: List<PlaybackStateId>,
    ): Set<PlaybackStateId> {
        if (inProgress.isEmpty()) return emptySet()
        val watched = selectWatched(userId, finished)
        val later = METADATA.`as`("later")
        return db
            .with(watched)
            .selectDistinct(PLAYBACK_STATE.ID)
            .from(PLAYBACK_STATE)
            .join(METADATA)
            .on(METADATA.ID.eq(PLAYBACK_STATE.METADATA_ID))
            // Keeps SQLite from reading the episodes of all shows.
            .crossJoin(later)
            .join(watched)
            .on(watched.field("id", WATCHED_MEDIA.METADATA_ID.dataType)!!.eq(later.ID))
            .where(
                PLAYBACK_STATE.ID.`in`(inProgress),
                later.ROOT_ID.eq(METADATA.ROOT_ID),
                later.isRegularEpisode(),
                row(later.PARENT_INDEX, later.INDEX).gt(row(METADATA.PARENT_INDEX, METADATA.INDEX)),
                watched.field("at", WATCHED_MEDIA.WATCHED_AT.dataType)!!.gt(PLAYBACK_STATE.UPDATED_AT),
            ).fetchAsync()
            .await()
            .mapTo(mutableSetOf()) { it.value1()!! }
    }

    /**
     * When the user watched titles to their end.
     *
     * @param finished positions at the end of an episode whose player is still open.
     */
    private fun selectWatched(
        userId: UserId,
        finished: List<PlaybackStateId>,
    ) = name("watched").fields("id", "at").`as`(
        select(WATCHED_MEDIA.METADATA_ID, WATCHED_MEDIA.WATCHED_AT)
            .from(WATCHED_MEDIA)
            .where(WATCHED_MEDIA.USER_ID.eq(userId))
            .unionAll(
                select(PLAYBACK_STATE.METADATA_ID, PLAYBACK_STATE.UPDATED_AT)
                    .from(PLAYBACK_STATE)
                    .where(PLAYBACK_STATE.ID.`in`(finished)),
            ).unionAll(
                select(MEDIA_LINK_EPISODE.METADATA_ID, PLAYBACK_STATE.UPDATED_AT)
                    .from(PLAYBACK_STATE)
                    .join(MEDIA_LINK_EPISODE)
                    .on(MEDIA_LINK_EPISODE.MEDIA_LINK_ID.eq(PLAYBACK_STATE.MEDIA_LINK_ID))
                    .where(PLAYBACK_STATE.ID.`in`(finished)),
            ),
    )

    /**
     * The episode after the one watched last of each show with the time of that, the show watched last comes first.
     *
     * @param finished see [selectWatched].
     */
    private suspend fun findNextEpisodes(
        userId: UserId,
        access: ContentAccess,
        finished: List<PlaybackStateId>,
        excludedShows: List<MetadataId>,
        limit: Int,
    ): List<Pair<MetadataId, Instant>> {
        val watched = selectWatched(userId, finished)
        val watchedId = watched.field("id", WATCHED_MEDIA.METADATA_ID.dataType)!!
        val watchedAt = watched.field("at", WATCHED_MEDIA.WATCHED_AT.dataType)!!

        val last = name("last").`as`(
            select(
                METADATA.ROOT_ID,
                METADATA.PARENT_INDEX,
                METADATA.INDEX,
                watchedAt.`as`("at"),
                rowNumber()
                    .over()
                    .partitionBy(METADATA.ROOT_ID)
                    // Episodes that were marked together have the same time.
                    .orderBy(watchedAt.desc(), METADATA.PARENT_INDEX.desc(), METADATA.INDEX.desc())
                    .`as`("place"),
            ).from(watched)
                .join(METADATA)
                .on(METADATA.ID.eq(watchedId))
                .where(METADATA.isRegularEpisode(), METADATA.ROOT_ID.notIn(excludedShows)),
        )
        val lastAt = last.field("at", WATCHED_MEDIA.WATCHED_AT.dataType)!!

        val next = name("next").`as`(
            select(
                METADATA.ID,
                lastAt.`as`("at"),
                rowNumber()
                    .over()
                    .partitionBy(METADATA.ROOT_ID)
                    .orderBy(METADATA.PARENT_INDEX, METADATA.INDEX)
                    .`as`("place"),
            ).from(last)
                .join(METADATA)
                .on(METADATA.ROOT_ID.eq(last.field(METADATA.ROOT_ID)))
                .leftJoin(HIDDEN_NEXT_UP)
                .on(HIDDEN_NEXT_UP.METADATA_ID.eq(METADATA.ROOT_ID), HIDDEN_NEXT_UP.USER_ID.eq(userId))
                .where(
                    last.field("place", Int::class.java)!!.eq(1),
                    METADATA.isRegularEpisode(),
                    row(METADATA.PARENT_INDEX, METADATA.INDEX)
                        .gt(row(last.field(METADATA.PARENT_INDEX), last.field(METADATA.INDEX))),
                    METADATA.ID.notIn(select(watchedId).from(watched)),
                    hasFile(METADATA.ID, access),
                    HIDDEN_NEXT_UP.HIDDEN_AT.isNull.or(HIDDEN_NEXT_UP.HIDDEN_AT.lt(lastAt)),
                ),
        )
        val nextId = next.field(METADATA.ID)!!
        val nextAt = next.field("at", WATCHED_MEDIA.WATCHED_AT.dataType)!!
        return db
            .with(watched, last, next)
            .select(nextId, nextAt)
            .from(next)
            .where(next.field("place", Int::class.java)!!.eq(1))
            .orderBy(nextAt.desc())
            .limit(limit)
            .fetchAsync()
            .await()
            .map { it[nextId]!! to it[nextAt]!! }
    }
}
