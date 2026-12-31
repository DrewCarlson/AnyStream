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

import anystream.acquisition.decision.FollowedGroups
import anystream.acquisition.decision.PresentFile
import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.decision.findUsualRuntimes
import anystream.acquisition.decision.groupItem
import anystream.acquisition.decision.ownFilesSince
import anystream.acquisition.decision.toLanguage
import anystream.db.LibraryDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.MediaRequestDao
import anystream.db.MonitoringChange
import anystream.db.QualityProfileDao
import anystream.db.ReplaceableFile
import anystream.db.RequestGrants
import anystream.db.StoredChoices
import anystream.db.TitleReleaseDateDao
import anystream.db.TitleSearchDao
import anystream.db.WantedEpisode
import anystream.db.WantedItemDao
import anystream.db.WantedTitle
import anystream.db.WantedTitleDao
import anystream.db.key
import anystream.library.files.LibraryFiles
import anystream.metadata.core.AwaitedEpisode
import anystream.metadata.core.findAwaitedEpisodeInterval
import anystream.models.LibraryId
import anystream.models.MetadataId
import anystream.models.SeasonGroupRow
import anystream.models.SuggestReason
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedTitleRow
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.WantedKey
import java.nio.file.FileSystem
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

private const val EPISODES_AT_ONCE = 500

/** An episode whose date changes by at least that is probably another one, as its id only stands for its number. */
private val MOVED_BY = 3.days

/** What nobody has decided for good, so turning something on is a new chance. */
private val ENDED_ATTEMPTS = setOf(SuggestReason.CANCELLED, SuggestReason.TOO_MANY_ATTEMPTS)

/**
 * What a person changes about a show.
 *
 * @property title as it is afterwards, with all of its versions, also those that the person can't see.
 * @property versionIds of those that are turned on. When the rule is turned on, all monitored ones.
 * @property includesMissing whether episodes that have aired already are downloaded. Otherwise they're only suggested.
 */
class ShowChange(
    val title: WantedTitle,
    val versionIds: Set<WantedVersionId> = emptySet(),
    val choices: MonitoringChange = MonitoringChange(),
    val includesMissing: Boolean = false,
)

class MissingEpisode(
    val version: WantedVersionRow,
    val episode: WantedEpisode,
)

/**
 * What a [ShowChange] turns on, without what was on already.
 *
 * @property upgradeCount also has the files of monitored episodes that were good enough before another quality profile was chosen.
 */
class ShowOutlook(
    val missing: List<MissingEpisode>,
    val upgradeCount: Int,
    val goneCount: Int,
)

/** @property items and [episodes] by the id of the episode. */
private class CheckedShowVersion(
    val version: WantedVersionRow,
    val profile: QualityProfile?,
    val items: Map<MetadataId, WantedItemRow>,
    val episodes: Map<MetadataId, CheckedEpisode>,
    /** The groups of seasons that are different now. */
    val learnedGroups: List<SeasonGroupRow>,
    private val grants: RequestGrants,
    now: Instant,
) {
    /** Where the metadata has got or lost an episode, so that the others have different contents now. */
    private val renumberedSeasons = items.values.mapNotNullTo(mutableSetOf()) { item ->
        episodes[item.metadataId]?.takeIf { item.isMovedTo(it.availability.at, now) }?.episode?.season
    }

    fun createItem(
        episode: CheckedEpisode,
        now: Instant,
    ): WantedItemRow {
        val item = WantedItemRow(
            versionId = version.id,
            metadataId = episode.episode.id,
            availabilityBasis = episode.availability.basis,
            fileState = episode.firstState,
            keepsFile = false,
            isMonitored = false,
        )
        return item.changedBy(episode, now, isNew = true)
    }

    fun change(
        item: WantedItemRow,
        now: Instant,
    ): WantedItemRow {
        // It stays as it is when the metadata doesn't have the episode anymore.
        val episode = episodes[item.metadataId] ?: return item
        return item.changedBy(episode, now, isNew = false)
    }

    private fun WantedItemRow.changedBy(
        checked: CheckedEpisode,
        now: Instant,
        isNew: Boolean,
    ): WantedItemRow =
        refreshed(version, checked.availability, checked.file, now) { changed ->
            changed.copy(
                isMonitored = checked.decision.isMonitored,
                requestGrantedAt = grants.find(changed, checked.episode.season),
                suggestsBecause = changed.suggestsBecause ?: findReason(checked, changed.fileState, now, isNew),
            )
        }

    private fun WantedItemRow.findReason(
        checked: CheckedEpisode,
        state: WantedFileState,
        now: Instant,
        isNew: Boolean,
    ): SuggestReason? {
        val airsAt = checked.availability.at
        // Its file can be another episode than the item says, so this doesn't only count for missing ones.
        val isRenumbered = if (isNew) checked.episode.season in renumberedSeasons else isMovedTo(airsAt, now)
        if (isRenumbered) return SuggestReason.RENUMBERED
        // Turning it on decides about all of them. What was requested isn't held back, see [WantedItemDao.saveEpisodes].
        val isSearched = isWanted(version, checked.decision.isMonitored, isRequested = false) && version.managedBy == null
        if (!isSearched || state != WantedFileState.NONE) return null
        val wasOff = isNew || isMonitored != true
        if (wasOff && checked.decision.hasOtherOrder) return SuggestReason.ADDED_LATER
        val hadNotAired = availableAt.let { it == null || it > now }
        val isOld = airsAt != null && (airsAt < now - NEW_FOR || airsAt < (version.monitoredAt ?: version.createdAt).toStartOfDay())
        val takesOld = version.takesOldUntil?.let { it > now } == true
        return SuggestReason.ADDED_LATER.takeIf { (wasOff || hadNotAired) && isOld && !takesOld }
    }

    private fun WantedItemRow.isMovedTo(
        airsAt: Instant?,
        now: Instant,
    ): Boolean {
        val before = availableAt ?: return false
        return before <= now && airsAt != null && (airsAt - before).absoluteValue >= MOVED_BY
    }
}

/** @property firstState for a new item. */
private class CheckedEpisode(
    val episode: WantedEpisode,
    val decision: EpisodeDecision,
    val availability: Availability,
    val file: CheckedFile,
    val firstState: WantedFileState,
)

private class CheckedShow(
    val title: WantedTitle,
    val versions: List<CheckedShowVersion>,
)

/** What is found of the shows in one library, by the ids of the episodes. */
private class LibraryVideos(
    val present: Map<MetadataId, List<ReplaceableFile>>,
    val missing: Map<MetadataId, List<String>>,
)

/** What a [ShowChange] does with each item. */
internal class ShowPlan(
    val outlook: ShowOutlook,
    /** Whose searches end. */
    val turnedOff: Set<WantedKey>,
    private val turnedOn: Set<WantedKey>,
    private val decisions: Map<MetadataId, EpisodeDecision>,
    private val includesMissing: Boolean,
) {
    val missing: List<WantedKey> get() = outlook.missing.map { WantedKey(it.version.id, it.episode.id) }

    fun change(
        item: WantedItemRow,
        now: Instant,
    ): WantedItemRow {
        val decision = decisions[item.metadataId] ?: return item
        if (item.key !in turnedOn) return item.copy(isMonitored = decision.isMonitored)
        val hasNoFile = item.fileState == WantedFileState.NONE
        val hasAired = item.availableAt?.let { it <= now } == true
        val before = item.suggestsBecause
        val reason = when {
            hasNoFile && decision.hasOtherOrder -> SuggestReason.ADDED_LATER
            hasNoFile && hasAired -> SuggestReason.EXISTING.takeUnless { includesMissing }
            hasNoFile || before in ENDED_ATTEMPTS -> null
            else -> before
        }
        return item.copy(
            isMonitored = decision.isMonitored,
            suggestsBecause = reason,
            attemptsResetAt = if (before in ENDED_ATTEMPTS) now else item.attemptsResetAt,
        )
    }
}

/** Keeps the items of all episodes of wanted shows up to date, also of those that aren't monitored. For [WantedItems]. */
internal class ShowItems(
    private val wantedDao: WantedTitleDao,
    private val itemDao: WantedItemDao,
    private val dateDao: TitleReleaseDateDao,
    private val searchDao: TitleSearchDao,
    private val profileDao: QualityProfileDao,
    private val releaseDao: MediaLinkReleaseDao,
    private val libraryDao: LibraryDao,
    private val requestDao: MediaRequestDao,
    private val deletedTitles: DeletedTitles,
    private val seasonGroups: SeasonGroups,
    private val library: LibraryFiles,
    private val fs: FileSystem,
    clock: Clock,
) {
    private val versionFiles = VersionFiles(clock)

    /** @return the shows of which something was stored. */
    suspend fun update(
        titles: List<WantedTitle>,
        now: Instant,
    ): Set<MetadataId> {
        val changed = mutableSetOf<MetadataId>()
        for (show in check(titles, wantedDao.findChoices(titles.map { it.title.metadataId }), now)) {
            val id = show.title.title.metadataId
            for (version in show.versions) if (save(version, now)) changed += id
            show.findRefreshInterval(now)?.let { dateDao.refreshBy(listOf(id), now + it) }
        }
        return changed
    }

    private suspend fun save(
        checked: CheckedShowVersion,
        now: Instant,
    ): Boolean {
        seasonGroups.learn(checked.learnedGroups)
        val unbound = checked.episodes.values
            .mapNotNull { it.file.found.unbound }
            .distinctBy { it.link.id }
        itemDao.bindFiles(unbound.map { versionFiles.toRelease(it, checked.version, checked.profile) })
        val added = checked.episodes.values
            .filter { it.episode.id !in checked.items }
            .map { checked.createItem(it, now) }
        // Without a transaction, as usually nothing has changed.
        if (added.isEmpty() && checked.items.values.all { checked.change(it, now) == it }) return checked.learnedGroups.isNotEmpty()
        itemDao.saveEpisodes(checked.version.id, added) { checked.change(it, now) }
        return true
    }

    /** All episodes as they would be stored. */
    suspend fun preview(
        titles: List<WantedTitle>,
        now: Instant,
    ): List<WantedItemRow> =
        check(titles, wantedDao.findChoices(titles.map { it.title.metadataId }), now)
            .flatMap { it.versions }
            .flatMap { version -> version.episodes.values.map { version.describe(it, now) } }

    private fun CheckedShowVersion.describe(
        episode: CheckedEpisode,
        now: Instant,
    ): WantedItemRow = items[episode.episode.id]?.let { change(it, now) } ?: createItem(episode, now)

    /** The show doesn't have to be wanted yet. */
    suspend fun plan(
        change: ShowChange,
        now: Instant,
    ): ShowPlan {
        val id = change.title.title.metadataId
        val present = wantedDao.find(id)
        val stored = wantedDao.findChoices(listOf(id))[id] ?: StoredChoices()
        val order = wantedDao.findAppliedOrders(listOf(id))[id]
        val versions = check(listOf(change.title), mapOf(id to stored.changedBy(change.choices)), now).single().versions
        val episodes = versions.firstOrNull()?.episodes.orEmpty()
        val before = present
            ?.let { title ->
                val choices = title.title.toChoices(order, stored)
                episodes.mapValues { (_, checked) -> decide(checked.episode, choices) }
            }.orEmpty()
        val wereMonitored = present
            ?.versions
            .orEmpty()
            .filter { it.isMonitored == true }
            .map { it.id }
            .toSet()

        val profilesBefore = present?.versions.orEmpty().associate { it.id to it.qualityProfileId }

        val missing = mutableListOf<MissingEpisode>()
        val turnedOn = mutableSetOf<WantedKey>()
        val turnedOff = mutableSetOf<WantedKey>()
        var upgradeCount = 0
        var goneCount = 0
        for (version in versions) {
            for (checked in version.episodes.values) {
                val item = version.describe(checked, now)
                val old = before[item.metadataId]
                val wasOn = version.version.id in wereMonitored && old?.isMonitored == true
                val isOn = version.version.isMonitored == true && checked.decision.isMonitored
                if (wasOn && !isOn) turnedOff += item.key
                // Nobody knew what was meant for it until now.
                val isDecidedNow = old?.hasOtherOrder == true && !checked.decision.hasOtherOrder &&
                    item.suggestsBecause == SuggestReason.ADDED_LATER
                if (isOn && wasOn && version.version.qualityProfileId != profilesBefore[version.version.id]) {
                    // It stays on, but its file isn't good enough for the new profile.
                    val wasComplete = version.items[item.metadataId]?.fileState == WantedFileState.COMPLETE
                    if (wasComplete && item.fileState == WantedFileState.BELOW_TARGET && !item.keepsFile) upgradeCount++
                }
                if (!isOn || (wasOn && !isDecidedNow)) continue
                turnedOn += item.key
                when (item.fileState) {
                    WantedFileState.NONE -> {
                        val hasAired = item.availableAt?.let { it <= now } == true
                        if (hasAired && !checked.decision.hasOtherOrder) missing += MissingEpisode(version.version, checked.episode)
                    }

                    WantedFileState.BELOW_TARGET -> {
                        if (!item.keepsFile) upgradeCount++
                    }

                    WantedFileState.GONE -> {
                        goneCount++
                    }

                    WantedFileState.COMPLETE, WantedFileState.UNKNOWN_SOURCE, WantedFileState.UNCLEAR -> {}
                }
            }
        }
        return ShowPlan(
            outlook = ShowOutlook(missing, upgradeCount, goneCount),
            turnedOff = turnedOff,
            turnedOn = turnedOn,
            decisions = episodes.mapValues { (_, checked) -> checked.decision },
            includesMissing = change.includesMissing,
        )
    }

    private suspend fun check(
        titles: List<WantedTitle>,
        choices: Map<MetadataId, StoredChoices>,
        now: Instant,
    ): List<CheckedShow> {
        if (titles.isEmpty()) return emptyList()
        val ids = titles.map { it.title.metadataId }
        val episodes = wantedDao.findEpisodes(ids).groupBy { it.showId }
        val orders = wantedDao.findAppliedOrders(ids)
        val runtimes = wantedDao.findUsualRuntimes(titles)
        val languages = searchDao.findInfos(ids).associate { it.metadataId to toLanguage(it.originalLanguage) }
        val profiles = profileDao.findAll().associate { it.id to profileDao.read(it) }
        val items = itemDao
            .findByVersions(titles.flatMap { it.versions }.map { it.id })
            .groupBy { it.versionId }
        val videos = titles
            .flatMap { title -> title.versions.map { it.libraryId to title.title.metadataId } }
            .distinct()
            .groupBy({ it.first }, { it.second })
            .mapValues { (libraryId, shows) -> findVideos(libraryId, shows, shows.flatMap { episodes[it].orEmpty() }.map { it.id }) }
        val disks = CheckedDisks(libraryDao, library, fs)
        val groups = seasonGroups.findAll(titles.flatMap { it.versions }.map { it.id })
        val requests = requestDao.findGrants(titles.flatMap { it.versions }.map { it.id })
        return titles.map { title ->
            val id = title.title.metadataId
            val stored = choices[id] ?: StoredChoices()
            val shown = title.title.toChoices(orders[id], stored)
            val requestsOfShow = title.versions.flatMap { requests[it.id].orEmpty() }
            val deleted = deletedTitles.findOf(requestsOfShow, episodes[id].orEmpty().map { it.id })
            val grants = RequestGrants(requestsOfShow, stored, orders[id], deleted)
            val decided = episodes[id].orEmpty().map { it to decide(it, shown) }
            val versions = title.versions.map { version ->
                val profile = profiles[version.qualityProfileId]
                val present = items[version.id].orEmpty().associateBy { it.metadataId }
                val found = videos.getValue(version.libraryId)
                val stored = groups[version.id].orEmpty()
                val order = orders[id].orEmpty()
                val learned = if (profile?.groupItem == null) {
                    emptyList()
                } else {
                    val facts = decided.mapNotNull { (episode, decision) ->
                        val files = found.present[episode.id].orEmpty()
                        val file = versionFiles.findFileOfGroup(files, version, title.versions, profile, languages[id])
                        episode.toEpisodeOfGroup(file, isWanted(version, decision.isMonitored, isRequested = false), present[episode.id])
                    }
                    SeasonGroupRules.findChanges(version.id, order, stored, facts, now)
                }
                val followed = if (profile?.groupItem == null) {
                    null
                } else {
                    val changed = learned.map { it.season }.toSet()
                    FollowedGroups(stored.filter { it.episodeOrder == order && it.season !in changed } + learned)
                }
                val checked = decided.associate { (episode, decision) ->
                    val item = present[episode.id]
                    val file = versionFiles.find(
                        files = found.present[episode.id].orEmpty(),
                        version = version,
                        versions = title.versions,
                        keepsFile = item?.keepsFile == true,
                        profile = profile,
                        language = languages[id],
                        followed = followed?.find(episode.season),
                        replaceRequestedAt = item?.replaceRequestedAt,
                        ownFilesSince = title.title.ownFilesSince,
                        runtimes = runtimes,
                    )
                    episode.id to check(episode, decision, file, item, version, found.missing[episode.id].orEmpty(), disks)
                }
                CheckedShowVersion(version, profile, present, checked, learned, grants, now)
            }
            CheckedShow(title, versions)
        }
    }

    private suspend fun check(
        episode: WantedEpisode,
        decision: EpisodeDecision,
        file: VersionFile,
        item: WantedItemRow?,
        version: WantedVersionRow,
        missingPaths: List<String>,
        disks: CheckedDisks,
    ): CheckedEpisode {
        val checked = disks.check(file, item?.fileState, version.libraryId) { missingPaths }
        // A library with many years is turned on at once, and what was deleted before has to stay away.
        val firstState = checked.findFirstState(staysDeleted = missingPaths.isNotEmpty())
        return CheckedEpisode(episode, decision, Availability.ofEpisode(episode.airsAt), checked, firstState)
    }

    private suspend fun findVideos(
        libraryId: LibraryId,
        showIds: List<MetadataId>,
        episodeIds: List<MetadataId>,
    ): LibraryVideos {
        val present = episodeIds
            .chunked(EPISODES_AT_ONCE)
            .flatMap { releaseDao.findVideos(libraryId, it) }
            // One with several episodes can be found more than once.
            .distinctBy { it.link.id }
        val missing = itemDao.findMissingVideos(libraryId, showIds)
        return LibraryVideos(
            present = present.flatMap { file -> file.titleIds.map { it to file } }.groupBy({ it.first }, { it.second }),
            missing = missing
                .flatMap { video -> video.titleIds.map { it to video.path.orEmpty() } }
                .groupBy({ it.first }, { it.second }),
        )
    }

    /** How soon the dates or titles are needed that some episodes don't have yet. */
    private fun CheckedShow.findRefreshInterval(now: Instant) =
        versions
            .mapNotNull { version ->
                val episodes = version.episodes.values.map { checked ->
                    val isRequested = version.items[checked.episode.id]?.isRequested == true
                    val isMissing = checked.file.found.state == null && version.items[checked.episode.id]?.fileState != WantedFileState.GONE
                    AwaitedEpisode(
                        season = checked.episode.season,
                        number = checked.episode.number,
                        title = checked.episode.title,
                        airsAt = checked.episode.airsAt,
                        isAwaited = isMissing && isWanted(version.version, checked.decision.isMonitored, isRequested),
                    )
                }
                findAwaitedEpisodeInterval(episodes, now)
            }.minOrNull()
}

/** @param item null for an episode that wasn't looked at yet. */
private fun WantedEpisode.toEpisodeOfGroup(
    file: PresentFile?,
    isMonitored: Boolean,
    item: WantedItemRow?,
): EpisodeOfGroup? {
    return EpisodeOfGroup(
        id = id,
        season = season ?: return null,
        number = number ?: return null,
        airsAt = airsAt,
        hasFile = file != null,
        group = file?.release?.group,
        importedAt = file?.importedAt,
        points = file?.points,
        isLookedFor = (isMonitored || item?.isRequested == true) && item?.keepsFile != true && item?.fileState != WantedFileState.GONE,
        lastSearchAt = item?.lastSearchAt,
    )
}

private fun decide(
    episode: WantedEpisode,
    choices: MonitoringChoices,
): EpisodeDecision = EpisodeMonitoring.decide(EpisodeOfShow(episode.id, episode.season, episode.airsAt), choices)

/** @param order see [WantedTitleDao.findAppliedOrders]. */
fun WantedTitleRow.toChoices(
    order: String?,
    stored: StoredChoices,
): MonitoringChoices =
    MonitoringChoices(
        rule = rule,
        ruleSetAt = ruleSetAt,
        order = order,
        seasons = stored.seasons,
        episodes = stored.episodes.associate { it.episodeId to it.isMonitored },
    )
