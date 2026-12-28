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
package anystream.service.imports.programs

import anystream.db.MetadataDao
import anystream.db.MonitoringChoiceDao
import anystream.db.ShowOrderDao
import anystream.db.StoredChoices
import anystream.db.TitleSearchDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitle
import anystream.db.WantedTitleDao
import anystream.db.findDefaultNumber
import anystream.db.tables.references.MEDIA_LINK_EPISODE
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.TITLE_SEARCH_INFO
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.MediaLinkEpisode
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.OrderPlace
import anystream.models.RemoteId
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import org.jooq.Condition
import org.jooq.DSLContext
import kotlin.time.Instant

private const val IDS_AT_ONCE = 500

/** The ids that other services have for a show of the server. */
internal class KnownShowIds(
    val id: MetadataId,
    val tmdbId: Int?,
    val tvdbId: Int?,
    val imdbId: String?,
    val addedAt: Instant,
)

/** The numbers that a show has in further orders. */
internal class StoredOrders(
    /** The one that is shown, empty for the usual one. */
    val applied: String,
    /** Those of the usual one, by the ids of the episodes. */
    val usual: Map<MetadataId, Pair<Int, Int>>,
    val others: List<List<OrderPlace>>,
)

/** What [ShowPlanner] needs to know of the server. Only reads. */
@SingleIn(ServerScope::class)
@Inject
class ShowLookup(
    private val db: DSLContext,
    private val metadata: MetadataDao,
    private val search: TitleSearchDao,
    private val wantedTitles: WantedTitleDao,
    private val wantedItems: WantedItemDao,
    private val choices: MonitoringChoiceDao,
    private val orders: ShowOrderDao,
    private val store: ProgramImportStore,
    private val changes: WantedChanges,
) {
    /** All shows with one of the ids, the oldest first. */
    internal suspend fun findShows(
        tmdbIds: Collection<Int>,
        tvdbIds: Collection<Int>,
        imdbIds: Collection<String>,
    ): List<KnownShowIds> {
        val byTmdb = tmdbIds.distinct().chunked(IDS_AT_ONCE).flatMap { metadata.findAllByTmdbIdsAndType(it, MediaType.TV_SHOW) }
        val byOthers = tvdbIds.distinct().chunked(IDS_AT_ONCE).flatMap { ids ->
            findIds(TITLE_SEARCH_INFO.TVDB_ID.`in`(ids))
        } + imdbIds.distinct().chunked(IDS_AT_ONCE).flatMap { ids ->
            findIds(TITLE_SEARCH_INFO.IMDB_ID.`in`(ids))
        }
        return findShows((byTmdb.map { it.id } + byOthers).distinct())
    }

    internal suspend fun findShows(ids: Collection<MetadataId>): List<KnownShowIds> =
        ids
            .chunked(IDS_AT_ONCE)
            .flatMap { group ->
                val infos = search.findInfos(group).associateBy { it.metadataId }
                metadata
                    .findAllByIds(group)
                    .filter { it.mediaType == MediaType.TV_SHOW }
                    .map { show -> KnownShowIds(show.id, show.tmdbId, infos[show.id]?.tvdbId, infos[show.id]?.imdbId, show.createdAt) }
            }.sortedBy { it.addedAt }

    private suspend fun findIds(condition: Condition): List<MetadataId> =
        db
            .select(TITLE_SEARCH_INFO.METADATA_ID)
            .from(TITLE_SEARCH_INFO)
            .where(condition)
            .awaitInto()

    internal suspend fun findEpisodes(showIds: Collection<MetadataId>): Map<MetadataId, List<EpisodeInfo>> =
        showIds.chunked(IDS_AT_ONCE).flatMap { db.findEpisodes(it) }.groupBy { it.showId }

    /** All episodes of files, except for the first one that the file itself has. */
    internal suspend fun findFurtherEpisodes(ids: Collection<MediaLinkId>): Map<MediaLinkId, List<MetadataId>> =
        ids.chunked(IDS_AT_ONCE).flatMap { db.findFurtherEpisodes(it) }.groupBy({ it.mediaLinkId }, { it.metadataId })

    internal suspend fun findFiles(paths: Set<String>): Map<String, KnownFileRow> = store.findFiles(paths)

    internal suspend fun findVersions(ids: Collection<String>): Map<String, WantedVersionRow> = store.findVersions(ids)

    internal suspend fun findWanted(ids: Collection<MetadataId>): Map<MetadataId, WantedTitle> =
        wantedTitles.findAll(ids).associateBy { it.title.metadataId }

    internal suspend fun findChoices(ids: Collection<MetadataId>): Map<MetadataId, StoredChoices> = choices.findAll(ids)

    /** The episodes of the versions for which a person has chosen a file. */
    internal suspend fun findWithChosenFile(ids: Collection<WantedVersionId>): Set<Pair<WantedVersionId, MetadataId>> =
        wantedItems.findByVersions(ids).filter { it.keepsFile }.mapTo(mutableSetOf()) { it.versionId to it.metadataId }

    internal suspend fun findOrders(
        showId: MetadataId,
        episodes: List<EpisodeInfo>,
    ): StoredOrders {
        val applied = orders.find(showId).applied
        val shown = episodes.toPlaces().takeIf { applied != null }
        val byRemoteId = episodes.mapNotNull { episode -> episode.remoteId?.let { it to episode.id } }.toMap()
        val files = orders.findFilePlaces(showId)?.map { OrderPlace(it.season, it.episode, byRemoteId[it.remoteId]) }
        return StoredOrders(
            applied = applied.orEmpty(),
            usual = episodes
                .mapNotNull { episode ->
                    val number = findDefaultNumber(episode.remoteId, episode.season, episode.number, applied) ?: return@mapNotNull null
                    episode.id to (number.season to number.episode)
                }.toMap(),
            others = listOfNotNull(shown, files),
        )
    }

    private fun List<EpisodeInfo>.toPlaces(): List<OrderPlace> =
        mapNotNull { episode ->
            if (episode.season == null || episode.number == null) null else OrderPlace(episode.season, episode.number, episode.id)
        }

    /** Asks the provider. */
    internal suspend fun findAiredOrder(
        tmdbId: Int,
        episodes: List<EpisodeInfo>,
    ): List<OrderPlace>? {
        val byRemoteId = episodes.mapNotNull { episode -> episode.remoteId?.let { it to episode.id } }.toMap()
        return changes
            .findAiredOrder(RemoteId.parseOrThrow("wire:tv:$tmdbId"))
            ?.map { OrderPlace(it.season, it.number, byRemoteId[it.episodeId?.canonical]) }
    }

    /** Asks the provider for the TMDB id. */
    internal suspend fun findTmdbId(
        title: String,
        year: Int?,
        tvdbId: Int?,
        imdbId: String?,
    ): Int? = changes.findShow(title, year, tvdbId, imdbId)
}

/** @param showIds at most 500. */
internal suspend fun DSLContext.findEpisodes(showIds: Collection<MetadataId>): List<EpisodeInfo> =
    select(
        METADATA.ID,
        METADATA.ROOT_ID,
        METADATA.PARENT_INDEX,
        METADATA.INDEX,
        METADATA.TITLE,
        METADATA.REMOTE_ID,
        METADATA.FIRST_AVAILABLE_AT,
    ).from(METADATA)
        .where(METADATA.ROOT_ID.`in`(showIds), METADATA.MEDIA_TYPE.eq(MediaType.TV_EPISODE))
        .fetchAsync()
        .await()
        .mapNotNull { (id, showId, season, number, title, remoteId, airsAt) ->
            if (id == null || showId == null) null else EpisodeInfo(id, showId, season, number, title, remoteId, airsAt)
        }

/** @param ids at most 500. */
internal suspend fun DSLContext.findFurtherEpisodes(ids: Collection<MediaLinkId>): List<MediaLinkEpisode> =
    selectFrom(MEDIA_LINK_EPISODE).where(MEDIA_LINK_EPISODE.MEDIA_LINK_ID.`in`(ids)).awaitInto()
