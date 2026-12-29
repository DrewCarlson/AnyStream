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
package anystream.db

import anystream.db.tables.records.MonitoredEpisodeRecord
import anystream.db.tables.records.MonitoredSeasonRecord
import anystream.db.tables.references.MONITORED_EPISODE
import anystream.db.tables.references.MONITORED_SEASON
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.MetadataId
import anystream.models.MonitoredEpisodeRow
import anystream.models.MonitoredSeasonRow
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import org.jooq.kotlin.coroutines.transactionCoroutine

/** The seasons and episodes of a show that differ from its rule. */
class StoredChoices(
    val seasons: List<MonitoredSeasonRow> = emptyList(),
    val episodes: List<MonitoredEpisodeRow> = emptyList(),
) {
    /** What is stored after the [change], see [MonitoringChoiceDao.change]. */
    fun changedBy(change: MonitoringChange): StoredChoices {
        val orders = change.seasons.mapTo(mutableSetOf()) { it.episodeOrder }
        val changedSeasons = change.removedSeasons + change.seasons.map { it.season }
        val changedEpisodes = change.removedEpisodes + change.episodes.map { it.episodeId }
        return StoredChoices(
            seasons = seasons.filter {
                !change.removesAll && it.season !in changedSeasons && (orders.isEmpty() || it.episodeOrder in orders)
            } + change.seasons,
            episodes = episodes.filter { !change.removesAll && it.episodeId !in changedEpisodes } + change.episodes,
        )
    }
}

/** Removals come first. */
class MonitoringChange(
    /** Added or replaced. Those of the show in other orders are gone then. */
    val seasons: List<MonitoredSeasonRow> = emptyList(),
    /** Added or replaced. */
    val episodes: List<MonitoredEpisodeRow> = emptyList(),
    /** They follow the rule again. */
    val removedSeasons: Set<Int> = emptySet(),
    val removedEpisodes: Set<MetadataId> = emptySet(),
    /** Whether everything follows the rule again. */
    val removesAll: Boolean = false,
)

/** What was chosen for single seasons and episodes. It goes with the show. */
@SingleIn(ServerScope::class)
@Inject
class MonitoringChoiceDao(
    private val db: DSLContext,
) {
    suspend fun find(showId: MetadataId): StoredChoices = findAll(listOf(showId))[showId] ?: StoredChoices()

    /** Without the shows that have none. */
    suspend fun findAll(showIds: Collection<MetadataId>): Map<MetadataId, StoredChoices> =
        showIds
            .distinct()
            .chunked(WANTED_QUERY_IDS)
            .flatMap { ids ->
                val seasons = db
                    .selectFrom(MONITORED_SEASON)
                    .where(MONITORED_SEASON.METADATA_ID.`in`(ids))
                    .orderBy(MONITORED_SEASON.SEASON)
                    .awaitInto<MonitoredSeasonRow>()
                    .groupBy { it.metadataId }
                val episodes = db
                    .selectFrom(MONITORED_EPISODE)
                    .where(MONITORED_EPISODE.METADATA_ID.`in`(ids))
                    .awaitInto<MonitoredEpisodeRow>()
                    .groupBy { it.metadataId }
                (seasons.keys + episodes.keys).map { it to StoredChoices(seasons[it].orEmpty(), episodes[it].orEmpty()) }
            }.toMap()

    /** In one transaction. [WantedTitleDao.turnOn] does it together with the items, which has to be used when something is turned on. */
    suspend fun change(
        showId: MetadataId,
        change: MonitoringChange,
    ) {
        db.transactionCoroutine { configuration -> configuration.dsl().changeChoices(showId, change) }
    }
}

internal suspend fun DSLContext.changeChoices(
    showId: MetadataId,
    change: MonitoringChange,
) {
    keepRefused(showId, change)
    val isSeason = MONITORED_SEASON.METADATA_ID.eq(showId)
    val isEpisode = MONITORED_EPISODE.METADATA_ID.eq(showId)
    if (change.removesAll) {
        deleteFrom(MONITORED_SEASON).where(isSeason).awaitFirstOrNull()
        deleteFrom(MONITORED_EPISODE).where(isEpisode).awaitFirstOrNull()
    }
    change.removedSeasons.chunked(WANTED_QUERY_IDS).forEach { seasons ->
        deleteFrom(MONITORED_SEASON).where(isSeason, MONITORED_SEASON.SEASON.`in`(seasons)).awaitFirstOrNull()
    }
    change.removedEpisodes.chunked(WANTED_QUERY_IDS).forEach { ids ->
        deleteFrom(MONITORED_EPISODE).where(isEpisode, MONITORED_EPISODE.EPISODE_ID.`in`(ids)).awaitFirstOrNull()
    }
    val orders = change.seasons.map { it.episodeOrder }.distinct()
    if (orders.isNotEmpty()) {
        deleteFrom(MONITORED_SEASON).where(isSeason, MONITORED_SEASON.EPISODE_ORDER.notIn(orders)).awaitFirstOrNull()
    }
    change.seasons.forEach { season ->
        val record = MonitoredSeasonRecord(season.copy(metadataId = showId))
        insertInto(MONITORED_SEASON)
            .set(record)
            .onConflict(MONITORED_SEASON.METADATA_ID, MONITORED_SEASON.SEASON)
            .doUpdate()
            .set(record)
            .awaitFirstOrNull()
    }
    change.episodes.forEach { episode ->
        val record = MonitoredEpisodeRecord(episode.copy(metadataId = showId))
        insertInto(MONITORED_EPISODE)
            .set(record)
            .onConflict(MONITORED_EPISODE.EPISODE_ID)
            .doUpdate()
            .set(record)
            .awaitFirstOrNull()
    }
    updateGrantsOf(showId)
}
