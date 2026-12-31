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

import anystream.acquisition.automation.AutomationGate
import anystream.acquisition.decision.BEST_FIRST
import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.decision.toPresentFile
import anystream.acquisition.decision.toText
import anystream.acquisition.provider.EnabledReleaseProvider
import anystream.acquisition.provider.ReleaseProviders
import anystream.acquisition.release.ReleaseParser
import anystream.acquisition.search.FOREIGN_TITLES
import anystream.acquisition.tracking.isOnlyKept
import anystream.db.AcquisitionDao
import anystream.db.AcquisitionEntry
import anystream.db.MediaLinkReleaseDao
import anystream.db.QualityProfileDao
import anystream.db.ReleaseSearchDao
import anystream.db.StoredReleaseDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitle
import anystream.db.WantedTitleDao
import anystream.db.key
import anystream.di.ServerScope
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionState
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.QualityProfileId
import anystream.models.QualityProfileRow
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseSearchId
import anystream.models.ReleaseSearchRow
import anystream.models.StartObstacle
import anystream.models.StoredSearchPurpose
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedState
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.WantedKey
import anystream.models.api.WantedStatus
import anystream.models.api.WantedSuggestion
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private val RUNNING_STATES =
    setOf(AcquisitionState.SENDING, AcquisitionState.CHECKING, AcquisitionState.DOWNLOADING, AcquisitionState.IMPORTING)

private const val FILES_AT_ONCE = 500

/** Describes how far the server is with wanted movies and episodes, for the API. */
@SingleIn(ServerScope::class)
@Inject
class WantedStatuses(
    private val wantedDao: WantedTitleDao,
    private val itemDao: WantedItemDao,
    private val acquisitionDao: AcquisitionDao,
    private val storedDao: StoredReleaseDao,
    private val searchDao: ReleaseSearchDao,
    private val profileDao: QualityProfileDao,
    private val releaseDao: MediaLinkReleaseDao,
    private val providers: ReleaseProviders,
    private val gate: AutomationGate,
    private val clock: Clock,
) {
    private val parser = ReleaseParser(clock)

    private class Facts(
        val downloads: Downloads,
        val stored: Map<ReleaseSearchId, ReleaseSearchRow>,
        val now: Instant,
    ) {
        /** @param item null for a movie that isn't checked yet. */
        fun findState(
            version: WantedVersionRow,
            item: WantedItemRow?,
        ): WantedState {
            val availableAt = item?.availableAt
            return findState(
                isWanted = isWanted(version, item),
                isManaged = version.managedBy != null,
                download = downloads.find(version, item?.metadataId ?: version.metadataId),
                fileState = item?.fileState,
                keepsFile = item?.keepsFile == true,
                purpose = item?.storedSearchId?.let(stored::get)?.purpose,
                isAvailable = availableAt?.let { it <= now },
            )
        }
    }

    /** Those that are running or need attention, by the movies and episodes that they bring. */
    private class Downloads(
        entries: List<AcquisitionEntry>,
    ) {
        private val byItem: Map<MetadataId, List<AcquisitionRow>> = entries
            .filter { it.acquisition.state in RUNNING_STATES || it.acquisition.state == AcquisitionState.NEEDS_ATTENTION }
            .flatMap { entry ->
                // Episodes that aren't taken from it are still missing.
                val wanted = entry.items.filter { it.state == AcquisitionItemState.WANTED }.map { it.metadataId }
                (listOfNotNull(entry.acquisition.metadataId) + wanted).distinct().map { it to entry.acquisition }
            }.groupBy({ it.first }, { it.second })

        val itemIds: Set<MetadataId> get() = byItem.keys

        /** The one that is shown with the movie or episode. */
        fun find(
            version: WantedVersionRow,
            itemId: MetadataId,
        ): AcquisitionRow? {
            val own = byItem[itemId].orEmpty().filter {
                it.versionId == version.id || (it.versionId == null && it.libraryId == version.libraryId)
            }
            return own.find { it.state in RUNNING_STATES && !it.isOnlyKept } ?: own.find { it.state == AcquisitionState.NEEDS_ATTENTION }
        }
    }

    /**
     * How many movies or episodes of each version have a state, of any number of titles. The [titles] have to be visible already.
     * What isn't checked yet isn't counted.
     */
    suspend fun countStates(
        titles: Collection<WantedTitle>,
        access: ContentAccess,
    ): Map<WantedVersionId, Map<WantedState, Int>> {
        val now = clock.now()
        val groups = itemDao.countAlike(now).groupBy { it.versionId }
        val downloads = Downloads(acquisitionDao.findRelevant(access))
        // Only few are loading, all others are counted by the database.
        val loading = itemDao.findAll(downloads.itemIds)
        val stored = if (loading.isEmpty()) emptyMap() else storedDao.findAll().associateBy { it.id }
        val facts = Facts(downloads, stored, now)
        val withoutDownloads = Facts(Downloads(emptyList()), stored, now)
        val loadingItems = loading.groupBy { it.versionId }
        return titles.flatMap { it.versions }.associate { version ->
            val counts = mutableMapOf<WantedState, Int>()
            groups[version.id].orEmpty().forEach { group ->
                val state = findState(
                    isWanted = isWanted(version, group.isMonitored, group.isRequested),
                    isManaged = version.managedBy != null,
                    download = null,
                    fileState = group.fileState,
                    keepsFile = group.keepsFile,
                    purpose = group.purpose,
                    isAvailable = group.isAvailable,
                )
                counts.merge(state, group.count, Int::plus)
            }
            loadingItems[version.id].orEmpty().forEach { item ->
                counts.merge(withoutDownloads.findState(version, item), -1, Int::plus)
                counts.merge(facts.findState(version, item), 1, Int::plus)
            }
            version.id to counts.filterValues { it > 0 }
        }
    }

    /** Only the states, of any number of movies. */
    suspend fun findStates(
        movies: Collection<WantedTitle>,
        access: ContentAccess,
    ): Map<WantedVersionId, WantedState> {
        val counts = countStates(movies, access)
        val versions = movies.flatMap { it.versions }
        val isAllChecked = versions.all { !counts[it.id].isNullOrEmpty() }
        val downloads = if (isAllChecked) emptyList() else acquisitionDao.findRelevant(access)
        val facts = Facts(Downloads(downloads), emptyMap(), clock.now())
        return versions.associate { version ->
            version.id to (counts[version.id]?.keys?.firstOrNull() ?: facts.findState(version, item = null))
        }
    }

    /** Only the states of all episodes of these versions of shows. */
    suspend fun findEpisodeStates(
        versions: Collection<WantedVersionRow>,
        access: ContentAccess,
    ): Map<WantedKey, WantedState> {
        if (versions.isEmpty()) return emptyMap()
        val byId = versions.associateBy { it.id }
        val items = itemDao.findByVersions(byId.keys)
        val facts = loadFacts(items, versions.map { it.metadataId }.distinct(), access)
        return items.associate { it.key to facts.findState(byId.getValue(it.versionId), it) }
    }

    /** What is loading of these versions, or needs attention, so that nothing else is downloaded for it. */
    suspend fun findLoading(
        versions: Collection<WantedVersionRow>,
        access: ContentAccess,
    ): Set<WantedKey> {
        val byId = versions.associateBy { it.id }
        val downloads = Downloads(acquisitionDao.findRelevant(access))
        return itemDao
            .findAll(downloads.itemIds)
            .filter { item -> byId[item.versionId]?.let { downloads.find(it, item.metadataId) } != null }
            .map { it.key }
            .toSet()
    }

    /** The day in UTC on which the next episode of a show airs, null when it isn't known. Today counts too. */
    suspend fun findNextAirDate(versions: Collection<WantedVersionRow>): LocalDate? =
        itemDao
            .findNextAirDates(versions.map { it.id }, clock.now().toStartOfDay())
            .values
            .minOrNull()
            ?.toLocalDateTime(TimeZone.UTC)
            ?.date

    /** @param titleIds the movies and shows, whose downloads are those of their episodes. */
    private suspend fun loadFacts(
        items: List<WantedItemRow>,
        titleIds: Collection<MetadataId>,
        access: ContentAccess,
    ) = Facts(
        downloads = Downloads(acquisitionDao.findRelevantByTitles(titleIds, access)),
        stored = items
            .mapNotNull { it.storedSearchId }
            .distinct()
            .mapNotNull { searchDao.find(it) }
            .associateBy { it.id },
        now = clock.now(),
    )

    /**
     * With everything that is known about these movies and episodes.
     *
     * @param access only decides about details of the downloads. The [keys] have to be visible already.
     * @return without those that aren't wanted.
     */
    suspend fun find(
        keys: Collection<WantedKey>,
        access: ContentAccess = ContentAccess.All,
    ): Map<WantedKey, WantedStatus> {
        val wanted = keys.toSet()
        val versions = wantedDao.findVersions(wanted.map { it.versionId }.distinct()).associateBy { it.id }
        val items = itemDao.findAll(wanted.map { it.metadataId }.distinct()).filter { it.key in wanted && it.versionId in versions }
        if (items.isEmpty()) return emptyMap()
        val facts = loadFacts(items, items.map { versions.getValue(it.versionId).metadataId }.distinct(), access)
        val sites = if (facts.stored.isEmpty()) emptyMap() else providers.findEnabled().associateBy { it.id }
        val profiles = profileDao.findAll().associateBy { it.id }
        val replaceable = items.filter { facts.findState(versions.getValue(it.versionId), it) == WantedState.UPGRADE_POSSIBLE }
        val qualities = findQualities(replaceable, versions, profiles)
        return items.associate { item ->
            val version = versions.getValue(item.versionId)
            item.key to facts.describe(version, item, sites, profiles, qualities[item.key], access)
        }
    }

    /** Of the present files of the [items]. */
    private suspend fun findQualities(
        items: List<WantedItemRow>,
        versions: Map<WantedVersionId, WantedVersionRow>,
        profiles: Map<QualityProfileId, QualityProfileRow>,
    ): Map<WantedKey, String> =
        items
            .groupBy { versions.getValue(it.versionId).libraryId }
            .flatMap { (libraryId, some) ->
                val files = some
                    .map { it.metadataId }
                    .distinct()
                    .chunked(FILES_AT_ONCE)
                    .flatMap { releaseDao.findVideos(libraryId, it) }
                    .distinctBy { it.link.id }
                    .flatMap { file -> file.titleIds.map { it to file } }
                    .groupBy({ it.first }, { it.second })
                some.mapNotNull { item ->
                    val profile = profiles[versions.getValue(item.versionId).qualityProfileId]?.toProfile() ?: return@mapNotNull null
                    val best = files[item.metadataId]
                        ?.filter { it.release?.versionId == item.versionId }
                        ?.map { it.toPresentFile(item.versionId, profile, originalLanguage = null) }
                        ?.minWithOrNull(BEST_FIRST)
                    best
                        ?.release
                        ?.quality
                        ?.toText()
                        ?.let { item.key to it }
                }
            }.toMap()

    private suspend fun Facts.describe(
        version: WantedVersionRow,
        item: WantedItemRow,
        sites: Map<ReleaseProviderId, EnabledReleaseProvider>,
        profiles: Map<QualityProfileId, QualityProfileRow>,
        presentQuality: String?,
        access: ContentAccess,
    ): WantedStatus {
        val search = item.storedSearchId?.let(stored::get)?.takeIf { it.purpose != StoredSearchPurpose.USED }
        val isOnlySuggesting = item.suggestsBecause != null &&
            gate.findObstacle(version, item.copy(suggestsBecause = null)) in setOf(StartObstacle.OFF, StartObstacle.SUGGESTS_ONLY)
        val state = findState(version, item)
        val download = downloads.find(version, item.metadataId)
        return WantedStatus(
            state = state,
            availableAt = item.availableAt,
            basis = item.availabilityBasis,
            nextSearchAt = item.nextSearchAt,
            lastSearchAt = item.lastSearchAt,
            seenCount = item.lastResult?.seenCount ?: 0,
            topReason = item.lastResult?.topReason?.takeUnless { access.isLimited && it in FOREIGN_TITLES },
            isSearching = item.searchRequestedAt != null,
            isUnanswered = item.lastResult?.isUnanswered == true,
            // Afterwards it isn't early anymore.
            earlyReleaseAt = item.earlyReleaseAt?.takeIf { (item.availableAt ?: Instant.DISTANT_FUTURE) > now },
            // Otherwise everything is only suggested, whatever happened to this movie or episode.
            suggestsBecause = item.suggestsBecause.takeUnless { isOnlySuggesting },
            suggestion = search?.describeSuggestion(sites, isEpisode = item.metadataId != version.metadataId),
            waitsUntil = search?.findEndOfWait(profiles[version.qualityProfileId]),
            acquisitionId = download?.id,
            obstacle = gate.findObstacle(version, item),
            keepsFile = item.keepsFile,
            isRequested = item.isRequested,
            wasSearched = item.lastSearchAt != null,
            isSearchPaused = state == WantedState.NEEDS_ATTENTION && download?.isSuperseded == false,
            isSourceUnknown = item.fileState == WantedFileState.UNKNOWN_SOURCE,
            presentQuality = presentQuality,
            targetQuality = presentQuality?.let { profiles[version.qualityProfileId]?.toProfile()?.findTargetText() },
        )
    }

    private fun QualityProfile.findTargetText(): String? =
        targetTier
            ?.let(tiers::getOrNull)
            ?.qualities
            ?.firstNotNullOfOrNull { it.toText() }

    /** Null when it waits for something else, like space. The time is only the next attempt then, and is moved again and again. */
    private fun ReleaseSearchRow.findEndOfWait(profile: QualityProfileRow?): Instant? {
        val found = foundAt.takeIf { purpose == StoredSearchPurpose.WAITING } ?: return null
        val waits = listOfNotNull(profile?.waitMinutes, profile?.protocolWaitMinutes).filter { it > 0 }
        return decideAt?.takeIf { end -> waits.any { found + it.minutes == end } }
    }

    private suspend fun ReleaseSearchRow.describeSuggestion(
        sites: Map<ReleaseProviderId, EnabledReleaseProvider>,
        isEpisode: Boolean,
    ): WantedSuggestion? {
        val releases = searchDao.findResults(id)
        val best = releases.firstOrNull() ?: return null
        return WantedSuggestion(
            searchId = id,
            releaseTitle = best.releaseTitle,
            quality = parser.parse(best.releaseTitle)?.quality?.toText(),
            sizeBytes = best.sizeBytes,
            providerName = sites[best.providerId]?.provider?.name,
            foundAt = foundAt ?: searchedAt,
            otherCount = releases.size - 1,
            episodeCount = if (isEpisode) itemIds.size else 0,
            needsThanks = sites[best.providerId]?.rules?.needsThanks == true,
        )
    }
}

private fun findState(
    isWanted: Boolean,
    isManaged: Boolean,
    download: AcquisitionRow?,
    fileState: WantedFileState?,
    keepsFile: Boolean,
    purpose: StoredSearchPurpose?,
    /** Null without a date. */
    isAvailable: Boolean?,
): WantedState =
    when {
        !isWanted -> WantedState.NOT_MONITORED
        isManaged -> WantedState.MANAGED_ELSEWHERE
        download != null && download.state in RUNNING_STATES -> WantedState.DOWNLOADING
        download != null -> WantedState.NEEDS_ATTENTION
        fileState == WantedFileState.GONE -> WantedState.FILE_GONE
        fileState == WantedFileState.UNCLEAR -> WantedState.FILE_UNCLEAR
        purpose == StoredSearchPurpose.SUGGESTED -> WantedState.SUGGESTED
        purpose == StoredSearchPurpose.WAITING -> WantedState.WAITING
        fileState == WantedFileState.COMPLETE || fileState == WantedFileState.UNKNOWN_SOURCE -> WantedState.COMPLETE
        fileState == WantedFileState.BELOW_TARGET -> if (keepsFile) WantedState.COMPLETE else WantedState.UPGRADE_POSSIBLE
        isAvailable == null -> WantedState.NO_DATE
        !isAvailable -> WantedState.NOT_RELEASED
        else -> WantedState.MISSING
    }
