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
package anystream.acquisition.wanted

import anystream.acquisition.automation.AutomationState
import anystream.acquisition.automation.GENERAL_OBSTACLES
import anystream.acquisition.search.JudgingRound
import anystream.acquisition.search.LocatedRelease
import anystream.acquisition.search.ReleaseGroup
import anystream.acquisition.search.SearchedRelease
import anystream.db.ReleaseSearchDao
import anystream.di.ServerScope
import anystream.models.AcquisitionStart
import anystream.models.ChosenBy
import anystream.models.MetadataId
import anystream.models.ReleaseSearchRow
import anystream.models.StartObstacle
import anystream.models.StoredSearchPurpose
import anystream.models.UserId
import anystream.models.WantedItemRow
import anystream.models.WantedVersionRow
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.time.Clock
import kotlin.time.Instant

/** What was found for episodes of a show. */
internal class EpisodeOffer(
    val version: WantedVersionRow,
    val locations: List<LocatedRelease>,
    /** The episodes that are looked for. */
    val itemIds: Set<MetadataId>,
    /** Those of them that a person wants. */
    val requestedIds: Set<MetadataId>,
    val start: AcquisitionStart,
    val searchedAt: Instant,
    val userId: UserId? = null,
    /** Is added to what was found. */
    val added: List<ReleaseSearchRow> = emptyList(),
    val needsPlace: Boolean = true,
    val round: JudgingRound? = null,
)

/**
 * @property releases all that were found, the best one first.
 * @property items the episodes that one of them was good enough for.
 */
internal class OfferedEpisodes(
    val releases: List<SearchedRelease>,
    val items: Set<MetadataId>,
)

/**
 * Divides what was found for episodes of a show into downloads, and has each of them started, suggested or kept. A movie needs none
 * of that. The title has to be locked, see [StoredReleases.locks].
 */
@SingleIn(ServerScope::class)
@Inject
class EpisodeOffers(
    private val automation: AutomationState,
    private val judge: WantedJudge,
    private val starts: WantedStarts,
    private val stored: StoredReleases,
    private val searchDao: ReleaseSearchDao,
    private val clock: Clock,
) {
    /** Episodes that are looked at together. What is only suggested never comes with a download. */
    private data class EpisodeKind(
        val chosenBy: ChosenBy,
        val isSuggested: Boolean,
        val hasSuggestReason: Boolean,
    )

    /** What was found for episodes of one [kind]. */
    private class DividedReleases(
        val kind: EpisodeKind,
        val judged: JudgedReleases,
    )

    /** @return null while nothing may be looked at. */
    internal suspend fun offerSearched(
        version: WantedVersionRow,
        items: List<WantedItemRow>,
        locations: List<LocatedRelease>,
        isAwaited: Boolean,
        round: JudgingRound?,
    ): OfferedEpisodes? {
        val now = clock.now()
        val wasRequested = items.filter { it.searchRequestedAt != null }.map { it.metadataId }.toSet()
        val itemIds = items.map { it.metadataId }.toSet()
        // Somebody can have ended it while the sites were asked.
        val requested = stored.findItems(version, itemIds).filter { it.metadataId in wasRequested && it.searchRequestedAt != null }
        val offered = decide(
            EpisodeOffer(
                version = version,
                locations = locations,
                itemIds = itemIds,
                requestedIds = requested.map { it.metadataId }.toSet(),
                start = AcquisitionStart.PLANNED_SEARCH,
                searchedAt = now,
                userId = requested.firstNotNullOfOrNull { it.searchRequestedBy },
                needsPlace = !(isAwaited && requested.isNotEmpty()),
                round = round,
            ),
        ) ?: return null
        // Suggestions stay, one of the sites may not have answered.
        val outdated = stored.findItems(version, itemIds - offered.items).filter { item ->
            item.storedSearchId?.let { searchDao.find(it) }?.hasWaitedTooLong(now) == true
        }
        stored.leave(version, outdated)
        return offered
    }

    /**
     * The newest releases only have some of the episodes, whose stored ones are still possible.
     *
     * @return null while nothing may be looked at.
     */
    internal suspend fun offerNew(
        version: WantedVersionRow,
        items: List<WantedItemRow>,
        locations: List<LocatedRelease>,
        round: JudgingRound?,
    ): OfferedEpisodes? {
        val now = clock.now()
        val rows = stored.findItems(version, items.map { it.metadataId }.toSet())
        val found = EpisodeOffer(
            version = version,
            locations = locations,
            itemIds = rows.map { it.metadataId }.toSet(),
            requestedIds = emptySet(),
            start = AcquisitionStart.FEED,
            searchedAt = now,
            round = round,
        )
        val divided = divide(found, rows) ?: return null
        val releases = divided.flatMap { it.judged.releases }
        val broughtIds = divided.findItems()
        if (broughtIds.isEmpty()) return OfferedEpisodes(releases, emptySet())
        val present = rows.filter { it.metadataId in broughtIds }.findSearches()
        // What a person asked for stays that way when a newer release appears.
        val requested = present.filter { it.chosenBy == ChosenBy.SEARCH_NOW && it.isFresh(now) }
        val offered = decide(
            EpisodeOffer(
                version = version,
                locations = locations,
                itemIds = broughtIds + present.flatMap { it.itemIds },
                requestedIds = requested.flatMap { it.itemIds }.toSet(),
                start = AcquisitionStart.FEED,
                searchedAt = now,
                userId = requested.firstNotNullOfOrNull { it.userId },
                added = present,
                round = round,
            ),
        )
        return OfferedEpisodes(releases, offered?.items.orEmpty())
    }

    /** Null while nothing may be looked at. */
    internal suspend fun decide(offer: EpisodeOffer): OfferedEpisodes? {
        var rows = stored.findItems(offer.version)
        var divided = divide(offer, rows) ?: return null
        // Until nothing new speaks against any of them. An item gets only one reason, so that this ends.
        while (true) {
            val rowsById = rows.associateBy { it.metadataId }
            val started = divided.filter { it.kind.chosenBy == ChosenBy.SERVER && !it.kind.isSuggested }.flatMap { it.judged.groups }
            val stopped = started.flatMap { it.items }.mapNotNull(rowsById::get).count { starts.addSuggestReason(it) != null }
            if (stopped == 0) break
            rows = stored.findItems(offer.version)
            divided = divide(offer, rows) ?: return null
        }
        for (part in divided) {
            for (group in part.judged.groups) decide(offer, part, group)
        }
        return OfferedEpisodes(
            releases = divided.flatMap { it.judged.releases },
            items = divided.findItems(),
        )
    }

    private fun List<DividedReleases>.findItems(): Set<MetadataId> = flatMap { it.judged.groups }.flatMap { it.items }.toSet()

    private suspend fun List<WantedItemRow>.findSearches(): List<ReleaseSearchRow> =
        mapNotNull { it.storedSearchId }.distinct().mapNotNull { searchDao.find(it) }

    private suspend fun decide(
        offer: EpisodeOffer,
        part: DividedReleases,
        releases: ReleaseGroup,
    ) {
        val items = stored.findItems(offer.version, releases.items).ifEmpty { return }
        val searches = items.findSearches()
        val group = WantedGroup(
            version = offer.version,
            items = items,
            stored = searches.singleOrNull()?.takeIf { search -> items.all { it.storedSearchId == search.id } },
        )
        val now = clock.now()
        val isRequested = part.kind.chosenBy == ChosenBy.SEARCH_NOW
        val added = offer.added.filter { it.isAddedTo(part.kind, now) && it.itemIds.any { id -> id in releases.items } }
        val found = OfferedReleases(
            releases = releases.releases,
            profile = part.judged.profile,
            chosenBy = part.kind.chosenBy,
            start = offer.start,
            userId = offer.userId.takeIf { isRequested },
            searchedAt = (added.map { it.searchedAt } + offer.searchedAt).min(),
            foundAt = (searches.mapNotNull { it.findStart(part.judged.profile) } + now).min(),
            needsPlace = offer.needsPlace,
        )
        if (part.kind.isSuggested) starts.suggest(group, found) else starts.decide(group, found)
    }

    /** Old releases aren't fresh enough to be downloaded, but still can be the best for a suggestion. */
    private fun ReleaseSearchRow.isAddedTo(
        kind: EpisodeKind,
        now: Instant,
    ): Boolean = isFresh(now) || (kind.isSuggested && purpose == StoredSearchPurpose.SUGGESTED)

    /**
     * Judges what was found, separately for each kind of episode.
     *
     * @param rows of the version, at least all that are looked for.
     * @return null when nothing of it may be used at the moment.
     */
    private suspend fun divide(
        offer: EpisodeOffer,
        rows: List<WantedItemRow>,
    ): List<DividedReleases>? {
        val obstacles = automation.openRound()
        val hasObstacle = automation.findGeneralObstacle() != null
        if (hasObstacle && offer.requestedIds.isEmpty()) return null
        val now = clock.now()
        val kinds = rows.groupBy { row ->
            val isRequested = row.metadataId in offer.requestedIds
            val obstacle = if (isRequested) null else obstacles.find(offer.version, row)
            when {
                isRequested -> {
                    EpisodeKind(ChosenBy.SEARCH_NOW, isSuggested = false, hasSuggestReason = false)
                }

                obstacle == StartObstacle.NOT_MONITORED || obstacle in GENERAL_OBSTACLES -> {
                    null
                }

                else -> {
                    // Without a date nobody knows whether it's really out.
                    val isSuggested = obstacle != null || row.availableAt == null
                    EpisodeKind(ChosenBy.SERVER, isSuggested, hasSuggestReason = row.suggestsBecause != null)
                }
            }
        }
        return kinds.mapNotNull { (kind, items) ->
            val searched = items.filter { it.metadataId in offer.itemIds }
            if (kind == null || searched.isEmpty()) return@mapNotNull null
            val group = WantedGroup(offer.version, searched, stored = null)
            val added = offer.added.filter { search -> search.isAddedTo(kind, now) && search.itemIds.any { it in group.itemIds } }
            val judged = judge.judge(
                group = group,
                chosenBy = kind.chosenBy,
                locations = stored.addTo(offer.locations, added),
                round = offer.round,
                needed = items.map { it.metadataId }.toSet(),
                ignoresMissingDates = kind.isSuggested,
            )
            judged?.let { DividedReleases(kind, it) }
        }
    }
}
