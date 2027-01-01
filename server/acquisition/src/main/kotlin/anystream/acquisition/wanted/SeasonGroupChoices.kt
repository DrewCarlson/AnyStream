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
import anystream.acquisition.decision.FollowedGroups
import anystream.acquisition.decision.PresentFile
import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.decision.findComparedSince
import anystream.acquisition.decision.findUsualRuntimes
import anystream.acquisition.decision.groupItem
import anystream.acquisition.decision.ownFilesSince
import anystream.acquisition.importing.decodeFileRelease
import anystream.acquisition.importing.decodeRelease
import anystream.acquisition.release.ReleaseParser
import anystream.acquisition.search.GroupStatistics
import anystream.db.AcquisitionDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.QualityProfileDao
import anystream.db.RecycledFileDao
import anystream.db.ReleaseSearchDao
import anystream.db.WantedEpisode
import anystream.db.WantedItemDao
import anystream.db.WantedTitle
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.models.AcquisitionId
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.ReleaseSearchId
import anystream.models.SeasonGroupRow
import anystream.models.StoredSearchPurpose
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.AcquisitionProblem
import anystream.models.api.EpisodeGroup
import anystream.models.api.PolicyMissing
import anystream.models.api.SeasonGroup
import anystream.models.api.SeasonGroupVersion
import anystream.models.api.SeasonGroupsResponse
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private const val OTHERS_SHOWN = 12

/** When a policy replaces a file for one of the group. */
private val REPLACING = setOf(PolicyMissing.WAIT, PolicyMissing.REPLACE_LATER)

/** Shows people whose releases each season has, and lets them decide about it. */
@SingleIn(ServerScope::class)
@Inject
class SeasonGroupChoices(
    private val groups: SeasonGroups,
    private val statistics: GroupStatistics,
    private val wantedDao: WantedTitleDao,
    private val itemDao: WantedItemDao,
    private val releaseDao: MediaLinkReleaseDao,
    private val profileDao: QualityProfileDao,
    private val searchDao: ReleaseSearchDao,
    private val acquisitionDao: AcquisitionDao,
    private val recycledDao: RecycledFileDao,
    private val wantedItems: WantedItems,
    private val downloads: WantedDownloads,
    private val clock: Clock,
) {
    private val versionFiles = VersionFiles(clock)
    private val parser = ReleaseParser(clock)

    private class EpisodeFacts(
        val episode: WantedEpisode,
        val item: WantedItemRow?,
        val file: PresentFile?,
        val acquisitionId: AcquisitionId?,
    ) {
        /** What a person has picked or kept stays. Another group than an unknown one isn't better for sure. */
        val canBeReplaced: Boolean
            get() = item?.keepsFile == false &&
                ((acquisitionId != null && file?.chosenBy != ChosenBy.PERSON) || (file?.ownSince != null && file.release?.group != null))
    }

    /** A version whose policy makes a difference between groups, with the episodes of all seasons. */
    private class Facts(
        val version: WantedVersionRow,
        val profile: QualityProfile,
        val episodes: List<EpisodeFacts>,
        val groups: FollowedGroups,
    ) {
        /** Requests are downloaded without it. */
        val isMonitored: Boolean get() = version.isMonitored == true || episodes.any { it.item?.isRequested == true }

        /** Specials only count for their own season, as most libraries don't have all of them. */
        fun hasEachFile(season: Int): Boolean =
            episodes
                .filter { it.episode.season == season || (it.episode.season ?: 0) > 0 }
                .all { it.file != null }
    }

    /**
     * @param season null for all of them.
     * @return without the versions whose policy treats all groups alike. Empty for a title that isn't monitored.
     */
    suspend fun find(
        showId: MetadataId,
        season: Int?,
        access: ContentAccess,
    ): SeasonGroupsResponse {
        val title = wantedDao.find(showId, access) ?: return SeasonGroupsResponse()
        val isOver = wantedDao.hasEnded(showId)
        return SeasonGroupsResponse(
            title.versions.mapNotNull { load(title, it) }.flatMap { facts ->
                val seasons = facts.episodes.mapNotNull { it.episode.season }.toSortedSet()
                seasons.filter { season == null || it == season }.map { number ->
                    SeasonGroupVersion(
                        versionId = facts.version.id,
                        libraryId = facts.version.libraryId,
                        label = facts.version.label,
                        group = facts.describe(number, isComplete = isOver && facts.hasEachFile(number)),
                        isMonitored = facts.isMonitored,
                    )
                }
            },
        )
    }

    /**
     * The next episodes come from this group. Present files stay.
     *
     * @param group null to follow the one of the next download.
     */
    suspend fun choose(
        versionId: WantedVersionId,
        season: Int,
        group: String?,
        access: ContentAccess,
    ) {
        val version = findVersion(versionId, season, access)
        val showId = version.metadataId
        groups.choose(
            SeasonGroupRow(
                versionId = versionId,
                season = season,
                episodeOrder = wantedDao.findAppliedOrders(listOf(showId))[showId].orEmpty(),
                releaseGroup = group.orEmpty(),
                isChosen = group != null,
                episodeId = null,
                updatedAt = clock.now(),
            ),
        )
        wantedItems.refresh(listOf(showId))
        // Something can wait for the group from before.
        downloads.decideSoon(showId)
    }

    /**
     * Looks for releases of the group for the episodes that have a file of another one. Each file stays until a better one was imported,
     * and the searches and downloads have the same limits as all others.
     */
    suspend fun replaceOthers(
        versionId: WantedVersionId,
        season: Int,
        access: ContentAccess,
    ) {
        val version = findVersion(versionId, season, access)
        val title = wantedDao.find(version.metadataId, access) ?: throw AcquisitionException(AcquisitionProblem.TITLE_NOT_FOUND)
        val facts = load(title, version) ?: throw AcquisitionException(AcquisitionProblem.NOT_POSSIBLE_NOW)
        // Everything would be searched for nothing, as a file is never replaced for its group then.
        if (facts.profile.groupItem?.missing !in REPLACING) throw AcquisitionException(AcquisitionProblem.NOT_POSSIBLE_NOW)
        val followed = facts.groups.find(season) ?: throw AcquisitionException(AcquisitionProblem.NOT_POSSIBLE_NOW)
        val now = clock.now()
        val replaced = facts.episodes
            .filter { it.episode.season == season && it.canBeReplaced }
            .filter { it.file?.release?.let { name -> !name.group.equals(followed.name, ignoreCase = true) } == true }
            .map { it.episode.id }
            .toSet()
        if (replaced.isEmpty()) return
        itemDao.updateAll(versionId) { if (it.metadataId in replaced) it.copy(replaceRequestedAt = now) else it }
        wantedItems.refresh(listOf(version.metadataId))
    }

    private suspend fun findVersion(
        versionId: WantedVersionId,
        season: Int,
        access: ContentAccess,
    ): WantedVersionRow {
        val showId = wantedDao.findVersion(versionId)?.metadataId
        return showId
            ?.let { wantedDao.find(it, access) }
            ?.versions
            ?.find { it.id == versionId }
            ?.takeIf { wantedDao.findEpisodes(listOf(showId)).any { episode -> episode.season == season } }
            ?: throw AcquisitionException(AcquisitionProblem.TITLE_NOT_FOUND)
    }

    private suspend fun load(
        title: WantedTitle,
        version: WantedVersionRow,
    ): Facts? {
        val profile = profileDao.find(version.qualityProfileId)?.let { profileDao.read(it) } ?: return null
        val followed = groups.find(version, profile) ?: return null
        val episodes = wantedDao.findEpisodes(listOf(version.metadataId))
        val items = itemDao.findByVersions(listOf(version.id)).associateBy { it.metadataId }
        val runtimes = wantedDao.findUsualRuntimes(listOf(title))
        val files = releaseDao
            .findVideos(version.libraryId, episodes.map { it.id })
            .flatMap { file -> file.titleIds.map { it to file } }
            .groupBy({ it.first }, { it.second })
        return Facts(
            version = version,
            profile = profile,
            episodes = episodes.map { episode ->
                val found = versionFiles.findFileOfGroup(
                    files = files[episode.id].orEmpty(),
                    version = version,
                    versions = title.versions,
                    profile = profile,
                    language = null,
                    ownFilesSince = title.title.ownFilesSince,
                    runtimes = runtimes,
                )
                val link = files[episode.id].orEmpty().find { it.link.id == found?.id }
                EpisodeFacts(
                    episode = episode,
                    item = items[episode.id],
                    file = found,
                    acquisitionId = link?.release?.acquisitionId,
                )
            },
            groups = followed,
        )
    }

    private suspend fun Facts.describe(
        season: Int,
        isComplete: Boolean,
    ): SeasonGroup {
        val row = groups.findRow(season)?.takeIf { it.releaseGroup.isNotEmpty() }
        val usual = row?.let { statistics.find(it.releaseGroup) }
        val ofShow = episodes
            .sortedByDescending { it.episode.season == season }
            .mapNotNull { it.file?.release?.group }
            .groupBy { it.lowercase() }
            .values
            .sortedByDescending { it.size }
            .map { it.first() }
        val ofSeason = episodes.filter { it.episode.season == season }
        val waiting = ofSeason.mapNotNull { it.item?.storedSearchId }.distinct().associateWith { id ->
            searchDao.findResults(id).mapNotNull { parser.parse(it.releaseTitle)?.group }
        }
        val learnedFrom = row?.episodeId?.let { id -> episodes.map { it.episode }.find { it.id == id && it.season == season } }
        return SeasonGroup(
            season = season,
            group = row?.releaseGroup,
            // Only for the season that it was chosen for.
            isChosen = row?.isChosen == true && row.season == season,
            labels = usual?.labels.orEmpty(),
            usualDelayMinutes = usual?.delayMinutes,
            learnedFromEpisode = learnedFrom?.number,
            episodes = ofSeason.mapNotNull { describe(it, row?.releaseGroup, waiting) },
            otherGroups = (ofShow + waiting.values.flatten())
                .distinctBy { it.lowercase() }
                .filter { !it.equals(row?.releaseGroup, ignoreCase = true) }
                .take(OTHERS_SHOWN),
            isComplete = isComplete,
        )
    }

    private suspend fun Facts.describe(
        facts: EpisodeFacts,
        followed: String?,
        waiting: Map<ReleaseSearchId, List<String>>,
    ): EpisodeGroup? {
        val item = facts.item
        val missing = profile.groupItem?.missing
        if (facts.file == null) {
            val found = item?.storedSearchId?.let(waiting::get).orEmpty()
            val isWaiting = followed != null &&
                missing == PolicyMissing.WAIT &&
                found.none { it.equals(followed, ignoreCase = true) } &&
                item?.let { isWaitingForPolicy(it) } == true
            return if (isWaiting) EpisodeGroup(facts.episode.id, group = null, waitsForGroup = true) else null
        }
        val group = facts.file.release?.group
        val replacedGroup = facts.acquisitionId
            ?.let { findReplacedGroup(it, facts.episode.id) }
            ?.takeIf { !it.equals(group, ignoreCase = true) }
        // Only what the server compares with as well: the group alone is no reason to replace a file that it didn't download.
        val expected = groups
            .find(facts.episode.season)
            ?.nameFor(group, findComparedSince(facts.file.importedAt, item?.replaceRequestedAt))
        val lacksGroup = expected != null && !expected.equals(group, ignoreCase = true)
        return EpisodeGroup(
            episodeId = facts.episode.id,
            group = group,
            searchesUntil = item?.improvesUntil?.takeIf {
                lacksGroup && item.fileState == WantedFileState.BELOW_TARGET && !item.keepsFile && item.nextSearchAt != null
            },
            replacedAt = facts.file.importedAt.takeIf { replacedGroup != null },
            replacedGroup = replacedGroup,
            canBeReplaced = facts.canBeReplaced,
        )
    }

    /** Not for one that waits for other reasons, like a client that is away. */
    private suspend fun Facts.isWaitingForPolicy(item: WantedItemRow): Boolean {
        val stored = item.storedSearchId?.let { searchDao.find(it) }?.takeIf { it.purpose == StoredSearchPurpose.WAITING } ?: return false
        val end = stored.foundAt?.let { it + (profile.policy?.waitMinutes ?: 0).minutes } ?: return false
        return end > clock.now() && stored.decideAt == end
    }

    private suspend fun findReplacedGroup(
        id: AcquisitionId,
        episodeId: MetadataId,
    ): String? =
        acquisitionDao
            .findReplaced(id)
            .mapNotNull { replaced -> replaced.recycledId?.let { recycledDao.find(it) } }
            .find { episodeId in it.metadataIds }
            ?.release
            ?.let(::decodeFileRelease)
            ?.release
            ?.let(::decodeRelease)
            ?.group
}
