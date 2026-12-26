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
package anystream.metadata.core

import anystream.db.EpisodeNumber
import anystream.db.FILE_PROVIDER
import anystream.db.saveAppliedOrder
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.SHOW_ORDER
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderRecord
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.RemoteId
import anystream.util.ObjectId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jooq.DSLContext
import kotlin.time.Instant

/**
 * @property seasons what has to be written, with the numbers that the show has here.
 * @property keptSeasons those that keep their details, as the provider returned another order.
 */
internal class ArrangedShow(
    val seasons: List<ProviderRecord.TvSeason>,
    val keptSeasons: Set<RemoteId>,
)

/**
 * Moves the episodes of a show to their place in another order. They keep their ids, so that files, watched states, edits and
 * pictures stay with them. Seasons stay by their number, and those without episodes are removed.
 */
internal class ShowOrderWriter(
    private val db: DSLContext,
) {
    private class Season(
        val id: MetadataId,
        val remoteId: String?,
        val number: Int?,
        val isFromFile: Boolean,
    )

    private class Episode(
        val id: MetadataId,
        val remoteId: String?,
        val number: EpisodeNumber?,
    )

    /** Has to be called before the seasons are written, and with the lock of the show. */
    suspend fun arrange(
        record: ProviderRecord.TvShow,
        showId: MetadataId,
        providerId: ProviderId,
        now: Instant,
    ): ArrangedShow =
        withContext(Dispatchers.IO) {
            db.transactionResult { configuration -> configuration.dsl().arrange(record, showId, providerId, now) }
        }

    private fun DSLContext.arrange(
        record: ProviderRecord.TvShow,
        showId: MetadataId,
        providerId: ProviderId,
        now: Instant,
    ): ArrangedShow {
        val stored = select(SHOW_ORDER.DISPLAY_ORDER, SHOW_ORDER.APPLIED_ORDER)
            .from(SHOW_ORDER)
            .where(SHOW_ORDER.METADATA_ID.eq(showId))
            .fetch()
            .toList()
            .firstOrNull()
        val display = stored?.value1()
        val applied = stored?.value2()
        val (seasons, episodes) = findSeasonsAndEpisodes(showId)
        if (record.order == null && display != null && applied != null) {
            return keepNumbers(record, seasons, episodes)
        }

        val targets = record.seasons
            .flatMap { season -> season.episodes.map { it.remoteId.canonical to season } }
            .toMap()
        val numbers = record.seasons
            .flatMap { it.episodes }
            .associate { it.remoteId.canonical to EpisodeNumber(it.seasonNumber, it.episodeNumber) }
        val moved = episodes.filter { it.remoteId in numbers && it.number != numbers[it.remoteId] }
        if (moved.isNotEmpty() || applied != record.order) {
            val seasonIds = HashMap<Int, MetadataId>()
            for (episode in moved) {
                val season = targets.getValue(episode.remoteId!!)
                val seasonId = seasonIds.getOrPut(season.seasonNumber) { findOrAddSeason(season, seasons, showId, providerId, now) }
                val number = numbers.getValue(episode.remoteId)
                update(METADATA)
                    .set(METADATA.PARENT_ID, seasonId)
                    .set(METADATA.PARENT_INDEX, number.season)
                    .set(METADATA.INDEX, number.episode)
                    .where(METADATA.ID.eq(episode.id))
                    .execute()
            }
            deleteEmptySeasons(showId, seasons, record.seasons.map { it.remoteId.canonical }.toSet())
        }
        if (stored != null || record.order != null) saveAppliedOrder(showId, record.order, record.orderSources)
        return ArrangedShow(record.seasons, keptSeasons = emptySet())
    }

    private fun DSLContext.findSeasonsAndEpisodes(showId: MetadataId): Pair<List<Season>, List<Episode>> {
        val rows = select(
            METADATA.ID,
            METADATA.REMOTE_ID,
            METADATA.MEDIA_TYPE,
            METADATA.PARENT_INDEX,
            METADATA.INDEX,
            METADATA.PROVIDER_ID,
        ).from(METADATA)
            .where(METADATA.ROOT_ID.eq(showId))
            .fetch()
            .toList()
        val seasons = rows.filter { it.value3() == MediaType.TV_SEASON }.map { row ->
            Season(row.value1()!!, row.value2(), row.value5(), isFromFile = row.value6() == FILE_PROVIDER)
        }
        val episodes = rows.filter { it.value3() == MediaType.TV_EPISODE }.map { row ->
            val season = row.value4()
            val number = row.value5()
            val episodeNumber = if (season != null && number != null) EpisodeNumber(season, number) else null
            Episode(row.value1()!!, row.value2(), episodeNumber)
        }
        return seasons to episodes
    }

    /** A new season gets its details when it is written. */
    private fun DSLContext.findOrAddSeason(
        season: ProviderRecord.TvSeason,
        known: List<Season>,
        showId: MetadataId,
        providerId: ProviderId,
        now: Instant,
    ): MetadataId {
        val remoteId = season.remoteId.canonical
        known.firstOrNull { it.remoteId == remoteId }?.let { return it.id }
        val ofFiles = known.firstOrNull { it.isFromFile && it.remoteId == null && it.number == season.seasonNumber }
        if (ofFiles != null) {
            update(METADATA).set(METADATA.REMOTE_ID, remoteId).where(METADATA.ID.eq(ofFiles.id)).execute()
            return ofFiles.id
        }
        val id = MetadataId(ObjectId.next())
        insertInto(METADATA)
            .set(METADATA.ID, id)
            .set(METADATA.REMOTE_ID, remoteId)
            .set(METADATA.ROOT_ID, showId)
            .set(METADATA.PARENT_ID, showId)
            .set(METADATA.INDEX, season.seasonNumber)
            .set(METADATA.TITLE, season.title)
            .set(METADATA.CREATED_AT, now)
            .set(METADATA.UPDATED_AT, now)
            .set(METADATA.MEDIA_KIND, MediaKind.TV)
            .set(METADATA.MEDIA_TYPE, MediaType.TV_SEASON)
            .set(METADATA.PROVIDER_ID, providerId.value)
            .execute()
        return id
    }

    /** Episodes that the provider removed can still be in a season. */
    private fun DSLContext.deleteEmptySeasons(
        showId: MetadataId,
        seasons: List<Season>,
        remaining: Set<String>,
    ) {
        val old = seasons.filter { !it.isFromFile && it.remoteId !in remaining }.map { it.id }
        if (old.isEmpty()) return
        val used = select(METADATA.PARENT_ID)
            .from(METADATA)
            .where(METADATA.ROOT_ID.eq(showId), METADATA.MEDIA_TYPE.eq(MediaType.TV_EPISODE))
            .fetch()
            .toList()
            .map { it.value1() }
            .toSet()
        val empty = old.filter { it !in used }
        if (empty.isNotEmpty()) deleteFrom(METADATA).where(METADATA.ID.`in`(empty)).execute()
    }

    /** Without the order, new episodes follow the one that is before them in the default order. */
    private fun keepNumbers(
        record: ProviderRecord.TvShow,
        seasons: List<Season>,
        episodes: List<Episode>,
    ): ArrangedShow {
        val numbers = LinkedHashMap<String, EpisodeNumber>()
        episodes.forEach { episode -> if (episode.remoteId != null && episode.number != null) numbers[episode.remoteId] = episode.number }
        val arranged = ArrayList<ProviderRecord.TvEpisode>()
        var lastSeason: Int? = null
        for (season in record.seasons.sortedBy { it.seasonNumber }) {
            for (episode in season.episodes) {
                val number = numbers.getOrPut(episode.remoteId.canonical) {
                    val target = if (season.seasonNumber == 0) 0 else lastSeason ?: season.seasonNumber
                    val taken = numbers.values.filter { it.season == target }.map { it.episode }
                    val isFree = target == 0 && episode.episodeNumber !in taken
                    EpisodeNumber(target, if (isFree) episode.episodeNumber else (taken.maxOrNull() ?: 0) + 1)
                }
                if (number.season != 0) lastSeason = number.season
                arranged += episode.copy(seasonNumber = number.season, episodeNumber = number.episode)
            }
        }
        val stored = seasons.filter { it.remoteId != null }.associateBy { it.number }
        val kept = HashSet<RemoteId>()
        val result = arranged.groupBy { it.seasonNumber }.toSortedMap().map { (number, found) ->
            val remoteId = stored[number]?.remoteId?.let(RemoteId::parse)?.also { kept += it }
            val season = record.seasons.firstOrNull { it.seasonNumber == number }
            if (remoteId == null) {
                checkNotNull(season).copy(episodes = found)
            } else {
                ProviderRecord.TvSeason(remoteId, record.remoteId, number, episodes = found)
            }
        }
        return ArrangedShow(result, kept)
    }
}
