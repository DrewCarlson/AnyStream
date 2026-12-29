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
package anystream.service.acquisition

import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.decision.SpaceCheck
import anystream.acquisition.wanted.EpisodeMonitoring
import anystream.acquisition.wanted.EpisodeOfShow
import anystream.acquisition.wanted.MonitoringChoices
import anystream.acquisition.wanted.ShowChange
import anystream.acquisition.wanted.USUAL_EPISODE_RUNTIME
import anystream.acquisition.wanted.WantedItems
import anystream.acquisition.wanted.estimateBytes
import anystream.acquisition.wanted.toProfile
import anystream.acquisition.wanted.toStartOfDay
import anystream.db.MetadataDao
import anystream.db.QualityProfileDao
import anystream.db.TitleSearchDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitle
import anystream.db.WantedTitleDao
import anystream.db.key
import anystream.di.ServerScope
import anystream.metadata.core.api.ProviderRecord
import anystream.models.MetadataId
import anystream.models.MonitoredSeasonRow
import anystream.models.MonitoringRule
import anystream.models.QualityProfileId
import anystream.models.WantedFileState
import anystream.models.WantedVersionRow
import anystream.models.api.MonitoringPreview
import anystream.models.api.WantedKey
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.time.Clock
import kotlin.time.Duration

/** Something else would be searched than what a person has seen, so nothing has changed. */
class OutdatedPreviewException(
    val preview: MonitoringPreview,
) : Exception("The preview is outdated")

/** Finds out what would be searched when a person turns something on, without changing anything. */
@SingleIn(ServerScope::class)
@Inject
class MonitoringPreviews(
    private val wantedDao: WantedTitleDao,
    private val itemDao: WantedItemDao,
    private val metadataDao: MetadataDao,
    private val searchDao: TitleSearchDao,
    private val profileDao: QualityProfileDao,
    private val wantedItems: WantedItems,
    private val space: SpaceCheck,
    private val clock: Clock,
) {
    /** A movie or episode that is searched, and about how large it gets. */
    class Missing(
        val version: WantedVersionRow,
        val sizeBytes: Long,
    )

    class Expected(
        val missing: List<Missing> = emptyList(),
        val upgradeCount: Int = 0,
        val goneCount: Int = 0,
    ) {
        val missingBytes: Long get() = missing.sumOf { it.sizeBytes }

        operator fun plus(other: Expected) =
            Expected(missing + other.missing, upgradeCount + other.upgradeCount, goneCount + other.goneCount)
    }

    /** Of the monitored versions that are [isIncluded]. The other ones still matter for whose file is whose. */
    suspend fun expectMovies(
        titles: Collection<WantedTitle>,
        isIncluded: (WantedVersionRow) -> Boolean = { true },
    ): Expected {
        val versions = titles.flatMap { it.versions }.filter { it.isMonitored == true && isIncluded(it) }
        if (versions.isEmpty()) return Expected()
        val items = wantedItems.preview(titles)
        val now = clock.now()
        val movies = metadataDao.findAllByIds(versions.map { it.metadataId }.distinct()).associateBy { it.id }
        val loaded = searchDao
            .findInfos(movies.keys)
            .filter { it.datesLoadedAt != null }
            .map { it.metadataId }
            .toSet()
        val missing = versions.filter { version ->
            val item = items[WantedKey(version.id, version.metadataId)] ?: return@filter false
            // Until its dates are loaded, the date of the item is only a guess that can be months too late.
            val isOut = version.metadataId !in loaded && movies[version.metadataId]?.firstAvailableAt?.let { it <= now } != false
            item.fileState == WantedFileState.NONE && (item.availableAt?.let { it <= now } == true || isOut)
        }
        val sizes = openSizes()
        return Expected(
            missing = missing.map { Missing(it, sizes.findMovie(it, movies[it.metadataId]?.runtime)) },
            upgradeCount = versions.count { version ->
                items[WantedKey(version.id, version.metadataId)]?.let { it.fileState == WantedFileState.BELOW_TARGET && !it.keepsFile } ==
                    true
            },
        )
    }

    suspend fun expectShows(changes: Collection<ShowChange>): Expected {
        val sizes = openSizes()
        return changes.fold(Expected()) { sum, change ->
            val outlook = wantedItems.previewChange(change)
            sum + Expected(
                missing = outlook.missing.map { Missing(it.version, sizes.findEpisode(it.version, it.episode.runtime)) },
                upgradeCount = outlook.upgradeCount,
                goneCount = outlook.goneCount,
            )
        }
    }

    /** Of the monitored episodes of these versions, as they're stored. There can be many thousands of them. */
    suspend fun expectEpisodes(
        versions: Collection<WantedVersionRow>,
        isLoading: (WantedKey) -> Boolean,
    ): Expected {
        val byId = versions.filter { it.isMonitored == true }.associateBy { it.id }
        val items = itemDao.findIncomplete(byId.keys).filterNot { isLoading(it.key) }
        if (items.isEmpty()) return Expected()
        val now = clock.now()
        val missing = items.filter { item -> item.fileState == WantedFileState.NONE && item.availableAt?.let { it <= now } == true }
        val shows = missing.map { byId.getValue(it.versionId).metadataId }.distinct()
        val runtimes = wantedDao.findEpisodes(shows).associate { it.id to it.runtime }
        val sizes = openSizes()
        return Expected(
            missing = missing.map { item ->
                val version = byId.getValue(item.versionId)
                Missing(version, sizes.findEpisode(version, runtimes[item.metadataId]))
            },
            upgradeCount = items.count { it.fileState == WantedFileState.BELOW_TARGET && !it.keepsFile },
        )
    }

    /**
     * Of a movie or some episodes that are known to be missing, whether they're monitored or not.
     *
     * @param version doesn't have to be stored.
     * @param runtimes of each of them, null when it isn't known.
     */
    suspend fun expectItems(
        version: WantedVersionRow,
        runtimes: List<Duration?>,
        isMovie: Boolean,
    ): Expected {
        val sizes = openSizes()
        return Expected(
            missing = runtimes.map { runtime ->
                Missing(version, if (isMovie) sizes.findMovie(version, runtime) else sizes.findEpisode(version, runtime))
            },
        )
    }

    /**
     * Of a title that the server doesn't have yet.
     *
     * @param seasons the only monitored ones of a show, null when the [rule] decides.
     */
    suspend fun expectNew(
        record: ProviderRecord,
        version: WantedVersionRow,
        rule: MonitoringRule?,
        seasons: Set<Int>?,
    ): Expected {
        if (version.isMonitored != true) return Expected()
        val now = clock.now()
        val sizes = openSizes()
        return when (record) {
            is ProviderRecord.Movie -> {
                val isOut = record.releaseDate?.let { it <= now } != false
                Expected(if (isOut) listOf(Missing(version, sizes.findMovie(version, record.runtime))) else emptyList())
            }

            is ProviderRecord.TvShow -> {
                val all = record.seasons.map { it.seasonNumber }.toSet()
                val choices = MonitoringChoices(
                    rule = rule,
                    ruleSetAt = now,
                    order = null,
                    seasons = seasons
                        ?.let { chosen -> all.map { MonitoredSeasonRow(version.metadataId, it, "", it in chosen, now) } }
                        .orEmpty(),
                    episodes = emptyMap(),
                )
                val missing = record.seasons.flatMap { it.episodes }.filter { episode ->
                    val airsAt = episode.airDate
                    val monitored = EpisodeOfShow(MetadataId(episode.remoteId.canonical), episode.seasonNumber, airsAt)
                    val airDay = airsAt?.toStartOfDay()
                    airDay != null && airDay <= now && EpisodeMonitoring.decide(monitored, choices).isMonitored
                }
                Expected(missing.map { Missing(version, sizes.findEpisode(version, it.runtime)) })
            }

            is ProviderRecord.TvSeason, is ProviderRecord.TvEpisode -> {
                Expected()
            }
        }
    }

    suspend fun describe(expected: Expected): MonitoringPreview =
        MonitoringPreview(
            missingCount = expected.missing.size,
            upgradeCount = expected.upgradeCount,
            missingBytes = expected.missingBytes,
            goneCount = expected.goneCount,
            freeBytes = findFreeBytes(expected),
        )

    /** On the disks that the missing files would go to. Null when none is missing, or when a disk doesn't say it. */
    suspend fun findFreeBytes(expected: Expected): Long? {
        val spaces = expected.missing
            .map { it.version }
            .distinctBy { it.libraryId to it.directoryId }
            .map { space.find(it) }
        return spaces
            .filterNotNull()
            .distinctBy { it.diskId }
            .sumOf { (it.freeBytes - it.reservedBytes).coerceAtLeast(0) }
            .takeIf { spaces.isNotEmpty() && null !in spaces }
    }

    /**
     * Throws an [OutdatedPreviewException] when something else would be searched than a person has [seen]. Sizes and disks change all the
     * time, and don't count.
     */
    suspend fun check(
        seen: MonitoringPreview?,
        findActual: suspend () -> Expected,
    ) {
        if (seen == null) return
        val actual = findActual()
        if (seen.missingCount != actual.missing.size || seen.upgradeCount != actual.upgradeCount) {
            throw OutdatedPreviewException(describe(actual))
        }
    }

    private suspend fun openSizes() = Sizes(profileDao.findAll().associate { it.id to it.toProfile() })

    private class Sizes(
        private val profiles: Map<QualityProfileId, QualityProfile>,
    ) {
        fun findMovie(
            version: WantedVersionRow,
            runtime: Duration?,
        ): Long = profiles[version.qualityProfileId]?.estimateBytes(runtime) ?: 0

        fun findEpisode(
            version: WantedVersionRow,
            runtime: Duration?,
        ): Long = profiles[version.qualityProfileId]?.estimateBytes(runtime, USUAL_EPISODE_RUNTIME) ?: 0
    }
}
