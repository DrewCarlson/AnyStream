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

import anystream.acquisition.AcquisitionException
import anystream.acquisition.FileChoiceException
import anystream.acquisition.search.FOREIGN_TITLES
import anystream.acquisition.search.LocatedRelease
import anystream.acquisition.search.ReleaseJudges
import anystream.acquisition.search.ReleaseStarter
import anystream.acquisition.search.SearchedRelease
import anystream.acquisition.search.StartRequest
import anystream.acquisition.search.StartResult
import anystream.acquisition.search.merge
import anystream.acquisition.search.toModel
import anystream.acquisition.tracking.AcquisitionQueue
import anystream.acquisition.tracking.Requester
import anystream.db.ReleaseSearchDao
import anystream.db.StoredReleaseDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionStart
import anystream.models.BlockedReleaseRow
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.ProviderProblem
import anystream.models.RefusalReason
import anystream.models.ReleaseSearchId
import anystream.models.ReleaseSearchResultRow
import anystream.models.RequestPurpose
import anystream.models.api.AcquisitionInfo
import anystream.models.api.AcquisitionProblem
import anystream.models.api.FoundRelease
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

/** Asking the sites for a release can take minutes, and nobody waits for that in front of a page. */
private val PERSON_WAIT = 10.seconds

/** What a person decides about the release that is shown for a movie or for episodes. */
@SingleIn(ServerScope::class)
@Inject
class WantedSuggestions(
    private val stored: StoredReleases,
    private val storedDao: StoredReleaseDao,
    private val searchDao: ReleaseSearchDao,
    private val wantedDao: WantedTitleDao,
    private val itemDao: WantedItemDao,
    private val judges: ReleaseJudges,
    private val starter: ReleaseStarter,
    private val queue: AcquisitionQueue,
    private val clock: Clock,
) {
    /** Everything about the release that is shown for a movie or for episodes, and what speaks for or against downloading it now. */
    suspend fun find(
        id: ReleaseSearchId,
        requester: Requester,
    ): FoundRelease {
        val group = findVisible(id, requester.access)
        val locations = loadLocations(group)
        val judge = judges.load(group.target, requester.access, ChosenBy.SEARCH_NOW)
        judge.compare(locations.flatten())
        val release = judge.judge(findShown(id, locations))
        // The reasons would tell what else there is.
        if (requester.access.isLimited && release.refusals.any { it.reason in FOREIGN_TITLES }) {
            throw AcquisitionException(AcquisitionProblem.SEARCH_NOT_FOUND)
        }
        return release.toModel()
    }

    private suspend fun loadLocations(group: WantedGroup): List<List<LocatedRelease>> =
        stored
            .load(checkNotNull(group.stored), RequestPurpose.PERSON)
            .merge()
            .values
            .toList()

    private suspend fun findShown(
        id: ReleaseSearchId,
        locations: List<List<LocatedRelease>>,
    ): List<LocatedRelease> {
        val firstKey = searchDao.findResults(id).firstOrNull()?.let { it.providerId to it.releaseKey }
        return locations.find { group -> group.any { (it.providerId to it.match.id) == firstKey } }
            ?: throw notLoaded(ProviderProblem.NOT_FOUND)
    }

    /**
     * Downloads the release that is shown for a movie or for episodes, and never another one.
     *
     * Throws an [AcquisitionException] with the refusal when something speaks against it by now, and a [FileChoiceException] when
     * one of several files has to be chosen.
     *
     * @param fileId of the one that was chosen.
     */
    suspend fun accept(
        id: ReleaseSearchId,
        requester: Requester,
        fileId: String? = null,
    ): AcquisitionInfo {
        val metadataId = findVisible(id, requester.access).titleId
        val startedId = withTitle(metadataId) {
            val group = findVisible(id, requester.access)
            val search = checkNotNull(group.stored)
            val locations = loadLocations(group)
            val shown = findShown(id, locations)
            val judge = judges.load(group.target, requester.access, ChosenBy.SEARCH_NOW)
            val release = judge.judge(shown)
            if (!release.isAccepted && !release.isOnlyUpToPerson) {
                // Nothing is wrong with the release when the client doesn't answer, which is told instead.
                if (release.has(RefusalReason.SPACE_UNKNOWN)) judges.checkClient(shown.first().protocol)
                throw refused(release, requester.access)
            }
            val others = judge.sort((locations - listOf(shown)).map(judge::judge)).filter { it.isGood }
            val result = starter.start(
                StartRequest(
                    release = release,
                    others = others,
                    target = group.target,
                    chosenBy = ChosenBy.SEARCH_NOW,
                    start = AcquisitionStart.PLANNED_SEARCH,
                    userId = requester.userId,
                    storedSearchId = id,
                    searchedAt = search.searchedAt,
                    isConfirmed = true,
                    fileId = fileId,
                ),
            )
            when (result) {
                is StartResult.Started -> {
                    replaceRenumbered(group)
                    result.id
                }

                is StartResult.Refused -> {
                    throw refused(result.release, requester.access)
                }

                is StartResult.SeveralFiles -> {
                    throw FileChoiceException(result.choice)
                }

                is StartResult.NotLoaded -> {
                    throw notLoaded(result.problem)
                }

                // Only the server has obstacles, and only a choice for a request can be unwanted.
                is StartResult.Obstacle, is StartResult.NotWanted -> {
                    throw AcquisitionException(AcquisitionProblem.NOT_POSSIBLE_NOW)
                }
            }
        }
        stored.reportChange(metadataId)
        return queue.find(startedId, requester.access) ?: throw AcquisitionException(AcquisitionProblem.DOWNLOAD_NOT_FOUND)
    }

    /** The person has chosen the release for these episodes as they are counted now, so their files don't have to stay. */
    private suspend fun replaceRenumbered(group: WantedGroup) {
        for (item in group.items.filter { it.isRenumbered }) {
            itemDao.update(item.versionId, item.metadataId) { if (it.isRenumbered) it.copy(suggestsBecause = null) else it }
        }
    }

    private suspend fun <T : Any> withTitle(
        metadataId: MetadataId,
        action: suspend () -> T,
    ): T = stored.locks.withLockWithin(metadataId, PERSON_WAIT, action) ?: throw AcquisitionException(AcquisitionProblem.NOT_POSSIBLE_NOW)

    private fun refused(
        release: SearchedRelease,
        access: ContentAccess,
    ) = AcquisitionException(
        problem = AcquisitionProblem.RELEASE_REFUSED,
        refusal = release.refusals.firstOrNull { !access.isLimited || it.reason !in FOREIGN_TITLES },
    )

    private fun notLoaded(problem: ProviderProblem) = AcquisitionException(AcquisitionProblem.RELEASE_NOT_LOADED, providerProblem = problem)

    /** The release that is shown isn't downloaded for the title anymore, the next one takes its place. */
    suspend fun reject(
        id: ReleaseSearchId,
        requester: Requester,
    ) {
        val metadataId = findVisible(id, requester.access).titleId
        withTitle(metadataId) {
            val group = findVisible(id, requester.access)
            val rows = searchDao.findResults(id)
            val rejected = rows.firstOrNull()
            if (rejected == null) {
                stored.forget(group)
                return@withTitle
            }
            val blocked = BlockedReleaseRow(
                metadataId = metadataId,
                libraryId = group.version.libraryId,
                protocol = rejected.protocol,
                infoHash = rejected.infoHash,
                releaseTitle = rejected.releaseTitle,
                providerId = rejected.providerId,
                releaseKey = rejected.releaseKey,
                sizeBytes = rejected.sizeBytes,
                publishedAt = rejected.publishedAt,
                reason = AcquisitionReason.BY_USER,
                blockedAt = clock.now(),
                userId = requester.userId,
            )
            val search = checkNotNull(group.stored).copy(id = ReleaseSearchId(ObjectId.next()))
            val others = rows
                .filterNot { it.isSameRelease(rejected) }
                .mapIndexed { index, row -> row.copy(searchId = search.id, position = index + 1) }
            storedDao.save(group.keys, search, others, blocked)
        }
        stored.reportChange(metadataId)
    }

    private fun ReleaseSearchResultRow.isSameRelease(other: ReleaseSearchResultRow): Boolean =
        protocol == other.protocol &&
            (
                releaseTitle.equals(other.releaseTitle, ignoreCase = true) ||
                    (infoHash != null && infoHash.equals(other.infoHash, ignoreCase = true))
            )

    /** Somebody else can have decided about it meanwhile, or a newer search has taken its place. */
    private suspend fun findVisible(
        id: ReleaseSearchId,
        access: ContentAccess,
    ): WantedGroup {
        val group = stored.findGroup(id) ?: throw AcquisitionException(AcquisitionProblem.SEARCH_NOT_FOUND)
        val isVisible = wantedDao
            .find(group.titleId, access)
            ?.versions
            .orEmpty()
            .any { it.id == group.version.id }
        if (!isVisible) throw AcquisitionException(AcquisitionProblem.SEARCH_NOT_FOUND)
        return group
    }
}
