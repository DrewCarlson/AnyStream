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
import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.decision.toPresentFile
import anystream.acquisition.decision.toText
import anystream.acquisition.provider.ReleaseProviders
import anystream.acquisition.release.ReleaseParser
import anystream.acquisition.search.FOREIGN_TITLES
import anystream.acquisition.tracking.isOnlyKept
import anystream.db.AcquisitionDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.QualityProfileDao
import anystream.db.ReleaseSearchDao
import anystream.db.StoredReleaseDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitle
import anystream.di.ServerScope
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
import anystream.models.api.WantedStatus
import anystream.models.api.WantedSuggestion
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private val RUNNING_STATES =
    setOf(AcquisitionState.SENDING, AcquisitionState.CHECKING, AcquisitionState.DOWNLOADING, AcquisitionState.IMPORTING)

/** Describes how far the server is with wanted movies, for the API. */
@SingleIn(ServerScope::class)
@Inject
class WantedStatuses(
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
        val items: Map<WantedVersionId, WantedItemRow>,
        val downloads: Map<MetadataId, List<AcquisitionRow>>,
        val stored: Map<ReleaseSearchId, ReleaseSearchRow>,
        val now: Instant,
    ) {
        /** The one that is shown with the version. */
        fun findDownload(version: WantedVersionRow): AcquisitionRow? {
            val own = downloads[version.metadataId].orEmpty().filter {
                it.versionId == version.id || (it.versionId == null && it.libraryId == version.libraryId)
            }
            return own.find { it.state in RUNNING_STATES && !it.isOnlyKept } ?: own.find { it.state == AcquisitionState.NEEDS_ATTENTION }
        }

        fun findState(version: WantedVersionRow): WantedState {
            val item = items[version.id]
            val download = findDownload(version)
            val purpose = item?.storedSearchId?.let(stored::get)?.purpose
            val availableAt = item?.availableAt
            return when {
                version.isMonitored != true -> WantedState.NOT_MONITORED
                version.managedBy != null -> WantedState.MANAGED_ELSEWHERE
                download != null && download.state in RUNNING_STATES -> WantedState.DOWNLOADING
                download != null -> WantedState.NEEDS_ATTENTION
                item?.fileState == WantedFileState.GONE -> WantedState.FILE_GONE
                item?.fileState == WantedFileState.UNCLEAR -> WantedState.FILE_UNCLEAR
                purpose == StoredSearchPurpose.SUGGESTED -> WantedState.SUGGESTED
                purpose == StoredSearchPurpose.WAITING -> WantedState.WAITING
                item?.fileState == WantedFileState.COMPLETE -> WantedState.COMPLETE
                item?.fileState == WantedFileState.UNKNOWN_SOURCE -> WantedState.COMPLETE
                item?.fileState == WantedFileState.BELOW_TARGET -> item.findStateBelowTarget()
                availableAt == null -> WantedState.NO_DATE
                availableAt > now -> WantedState.NOT_RELEASED
                else -> WantedState.MISSING
            }
        }

        private fun WantedItemRow.findStateBelowTarget() = if (keepsFile) WantedState.COMPLETE else WantedState.UPGRADE_POSSIBLE
    }

    /** Only the states, of any number of movies. */
    suspend fun findStates(
        movies: Collection<WantedTitle>,
        access: ContentAccess,
    ): Map<WantedVersionId, WantedState> {
        val facts = Facts(
            items = itemDao.findAll().associateBy { it.versionId },
            downloads = acquisitionDao.findRelevant(access).map { it.acquisition }.groupByTitle(),
            stored = storedDao.findAll().associateBy { it.id },
            now = clock.now(),
        )
        return movies.flatMap { it.versions }.associate { it.id to facts.findState(it) }
    }

    /** With everything that is known about these movies. Shows have none. */
    suspend fun find(
        movies: Collection<WantedTitle>,
        access: ContentAccess,
    ): Map<WantedVersionId, WantedStatus> {
        val ids = movies.map { it.title.metadataId }
        if (ids.isEmpty()) return emptyMap()
        val items = itemDao.findAll(ids).associateBy { it.versionId }
        val facts = Facts(
            items = items,
            downloads = acquisitionDao.findRelevantByTitles(ids, access).map { it.acquisition }.groupByTitle(),
            stored = items.values
                .mapNotNull { it.storedSearchId }
                .mapNotNull { searchDao.find(it) }
                .associateBy { it.id },
            now = clock.now(),
        )
        val siteNames = if (facts.stored.isEmpty()) emptyMap() else providers.findEnabled().associate { it.id to it.provider.name }
        val profiles = profileDao.findAll().associateBy { it.id }
        val versions = movies.flatMap { it.versions }
        val replaceable = versions.filter { facts.findState(it) == WantedState.UPGRADE_POSSIBLE }
        val qualities = findQualities(replaceable, profiles)
        return versions
            .mapNotNull { version ->
                val item = items[version.id] ?: return@mapNotNull null
                version.id to facts.describe(version, item, siteNames, profiles, qualities[version.id], access)
            }.toMap()
    }

    /** Of the present files of the [versions]. */
    private suspend fun findQualities(
        versions: List<WantedVersionRow>,
        profiles: Map<QualityProfileId, QualityProfileRow>,
    ): Map<WantedVersionId, String> =
        versions
            .groupBy { it.libraryId }
            .flatMap { (libraryId, some) ->
                val files = releaseDao.findVideos(libraryId, some.map { it.metadataId }.distinct()).groupBy { it.release?.versionId }
                some.mapNotNull { version ->
                    val profile = profiles[version.qualityProfileId]?.toProfile() ?: return@mapNotNull null
                    val best = files[version.id]
                        ?.map { it.toPresentFile(version.id, profile, originalLanguage = null) }
                        ?.minByOrNull { it.tier ?: Int.MAX_VALUE }
                    best
                        ?.release
                        ?.quality
                        ?.toText()
                        ?.let { version.id to it }
                }
            }.toMap()

    private suspend fun Facts.describe(
        version: WantedVersionRow,
        item: WantedItemRow,
        siteNames: Map<ReleaseProviderId, String>,
        profiles: Map<QualityProfileId, QualityProfileRow>,
        presentQuality: String?,
        access: ContentAccess,
    ): WantedStatus {
        val search = item.storedSearchId?.let(stored::get)?.takeIf { it.purpose != StoredSearchPurpose.USED }
        val isOnlySuggesting = item.suggestsBecause != null &&
            gate.findObstacle(version, item.copy(suggestsBecause = null)) in setOf(StartObstacle.OFF, StartObstacle.SUGGESTS_ONLY)
        return WantedStatus(
            state = findState(version),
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
            // Otherwise everything is only suggested, whatever happened to this movie.
            suggestsBecause = item.suggestsBecause.takeUnless { isOnlySuggesting },
            suggestion = search?.describeSuggestion(siteNames),
            waitsUntil = search?.findEndOfWait(profiles[version.qualityProfileId]),
            acquisitionId = findDownload(version)?.id,
            obstacle = gate.findObstacle(version, item),
            keepsFile = item.keepsFile,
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

    private suspend fun ReleaseSearchRow.describeSuggestion(siteNames: Map<ReleaseProviderId, String>): WantedSuggestion? {
        val releases = searchDao.findResults(id)
        val best = releases.firstOrNull() ?: return null
        return WantedSuggestion(
            searchId = id,
            releaseTitle = best.releaseTitle,
            quality = parser.parse(best.releaseTitle)?.quality?.toText(),
            sizeBytes = best.sizeBytes,
            providerName = siteNames[best.providerId],
            foundAt = foundAt ?: searchedAt,
            otherCount = releases.size - 1,
        )
    }

    private fun List<AcquisitionRow>.groupByTitle(): Map<MetadataId, List<AcquisitionRow>> =
        filter { it.metadataId != null }.groupBy { requireNotNull(it.metadataId) }
}
