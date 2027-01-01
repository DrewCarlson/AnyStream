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
package anystream.acquisition.policy

import anystream.acquisition.decision.FollowedGroup
import anystream.acquisition.decision.FollowedGroups
import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.decision.UsualRuntimes
import anystream.acquisition.decision.findUsualRuntimes
import anystream.acquisition.decision.groupItem
import anystream.acquisition.decision.ownFilesSince
import anystream.acquisition.decision.toLanguage
import anystream.acquisition.decision.withPolicy
import anystream.acquisition.wanted.SeasonGroups
import anystream.acquisition.wanted.VersionFiles
import anystream.acquisition.wanted.isWanted
import anystream.db.MediaLinkReleaseDao
import anystream.db.MetadataDao
import anystream.db.ReplaceableFile
import anystream.db.TitleSearchDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitle
import anystream.db.WantedTitleDao
import anystream.db.key
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedVersionRow
import anystream.models.api.PolicyEffect
import anystream.models.api.ReleasePolicy
import anystream.models.api.WantedKey
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.yield
import kotlin.time.Clock
import kotlin.time.Instant

private const val TITLES_AT_ONCE = 50
private const val TITLES_SHOWN = 10

/** Long enough for any file, as the days start again when a person asks for better ones. */
private const val ALL_DAYS = 100_000

/** Finds the files that a policy isn't content with. Changes nothing. */
@SingleIn(ServerScope::class)
@Inject
class PolicyEffects(
    private val wantedDao: WantedTitleDao,
    private val itemDao: WantedItemDao,
    private val releaseDao: MediaLinkReleaseDao,
    private val searchDao: TitleSearchDao,
    private val metadataDao: MetadataDao,
    private val seasonGroups: SeasonGroups,
    clock: Clock,
) {
    private class Found(
        val titleId: MetadataId,
        val file: ReplaceableFile,
    )

    private val versionFiles = VersionFiles(clock)

    /**
     * What could be replaced when all files are compared with the [policy]. Whether there is a better release is only known later.
     *
     * @param profile of the titles that are looked at.
     * @param access what the names of titles are limited to.
     */
    suspend fun find(
        profile: QualityProfile,
        policy: ReleasePolicy,
        access: ContentAccess,
    ): PolicyEffect {
        val changed = profile.withPolicy(policy.copy(stopAfterDays = ALL_DAYS), savedAt = null)
        val movies = wantedDao.findMovies().map { it.title.metadataId }.toSet()
        val titles = wantedDao.findAllWanted().filter { title -> title.versions.any { it.qualityProfileId == profile.id } }
        val found = LinkedHashMap<MediaLinkId, Found>()
        titles.chunked(TITLES_AT_ONCE).forEach { some ->
            find(some, movies, changed).forEach { found.putIfAbsent(it.file.link.id, it) }
            yield()
        }
        return PolicyEffect(
            fileCount = found.size,
            sizeBytes = found.values.sumOf { it.file.link.sizeBytes ?: 0 },
            titles = found.values
                .map { it.titleId }
                .distinct()
                .asFlow()
                .mapNotNull { metadataDao.find(it, access)?.title }
                .take(TITLES_SHOWN)
                .toList()
                .sortedBy { it.lowercase() },
        )
    }

    private suspend fun find(
        titles: List<WantedTitle>,
        movies: Set<MetadataId>,
        profile: QualityProfile,
    ): List<Found> {
        val shows = titles.map { it.title.metadataId }.filter { it !in movies }
        val episodes = if (shows.isEmpty()) emptyMap() else wantedDao.findEpisodes(shows).groupBy { it.showId }
        val languages = searchDao
            .findInfos(
                titles.map { it.title.metadataId },
            ).associate { it.metadataId to toLanguage(it.originalLanguage) }
        val versions = titles.flatMap { it.versions }.filter { it.qualityProfileId == profile.id }
        val items = itemDao.findByVersions(versions.map { it.id }).associateBy { it.key }
        val runtimes = wantedDao.findUsualRuntimes(titles)
        val hasGroups = shows.isNotEmpty() && profile.groupItem != null
        val orders = if (hasGroups) wantedDao.findAppliedOrders(shows) else emptyMap()
        val groups = if (hasGroups) seasonGroups.findAll(versions.map { it.id }) else emptyMap()
        return titles.flatMap { title ->
            val id = title.title.metadataId
            val seasons = episodes[id].orEmpty().associate { it.id to it.season }
            val ids = if (id in movies) listOf(id) else seasons.keys.toList()
            title.versions.filter { it.qualityProfileId == profile.id }.flatMap { version ->
                val files = HashMap<MetadataId, MutableList<ReplaceableFile>>()
                releaseDao.findVideos(version.libraryId, ids).forEach { file ->
                    file.titleIds.forEach { files.getOrPut(it, ::mutableListOf) += file }
                }
                val followed = FollowedGroups(groups[version.id].orEmpty().filter { it.episodeOrder == orders[id].orEmpty() })
                ids
                    .filter { isSearched(version, items[WantedKey(version.id, it)]) }
                    .flatMap { item ->
                        findBelowTarget(
                            files = files[item].orEmpty(),
                            version = version,
                            title = title,
                            profile = profile,
                            language = languages[id],
                            followed = followed.find(seasons[item]),
                            replaceRequestedAt = items[WantedKey(version.id, item)]?.replaceRequestedAt,
                            runtimes = runtimes,
                        )
                    }.map { Found(id, it) }
            }
        }
    }

    private fun isSearched(
        version: WantedVersionRow,
        item: WantedItemRow?,
    ): Boolean = version.managedBy == null && item?.keepsFile != true && isWanted(version, item)

    /** Without the files that the server doesn't replace unless somebody agrees. */
    private fun findBelowTarget(
        files: List<ReplaceableFile>,
        version: WantedVersionRow,
        title: WantedTitle,
        profile: QualityProfile,
        language: String?,
        followed: FollowedGroup?,
        replaceRequestedAt: Instant?,
        runtimes: UsualRuntimes,
    ): List<ReplaceableFile> {
        val found = versionFiles.find(
            files = files,
            version = version,
            versions = title.versions,
            keepsFile = false,
            profile = profile,
            language = language,
            followed = followed,
            replaceRequestedAt = replaceRequestedAt,
            ownFilesSince = title.title.ownFilesSince,
            runtimes = runtimes,
        )
        return if (found.state == WantedFileState.BELOW_TARGET) found.replaceable else emptyList()
    }
}
