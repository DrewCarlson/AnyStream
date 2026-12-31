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

import anystream.acquisition.AcquisitionException
import anystream.acquisition.tracking.Requester
import anystream.acquisition.wanted.ShowChange
import anystream.acquisition.wanted.WantedItems
import anystream.db.MonitoringChange
import anystream.db.WantedEpisode
import anystream.db.WantedTitle
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.MonitoredEpisodeRow
import anystream.models.MonitoredSeasonRow
import anystream.models.MonitoringRule
import anystream.models.QualityProfileId
import anystream.models.ReleaseNumbering
import anystream.models.UserId
import anystream.models.WantedTitleRow
import anystream.models.WantedVersionRow
import anystream.models.api.AcquisitionProblem
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.time.Clock

/** The rules that monitor episodes that aren't known yet. */
private val OPEN_RULES = setOf(MonitoringRule.ALL, MonitoringRule.NEW)

/**
 * What a person wants of a show.
 *
 * @property seasons the only monitored ones, null when the [rule] decides.
 */
class ShowWish(
    val rule: MonitoringRule?,
    val seasons: Set<Int>?,
    val numbering: ReleaseNumbering? = null,
    val includesMissing: Boolean = false,
)

/** Works out what the settings of a person mean for a show, and stores it. */
@SingleIn(ServerScope::class)
@Inject
class ShowChanges(
    private val wantedDao: WantedTitleDao,
    private val wantedItems: WantedItems,
    private val clock: Clock,
) {
    /**
     * The change of a show that somebody adds to a library, also when it's wanted already.
     *
     * @param second another version of a show that is new, see [anystream.acquisition.wanted.createSecondVersion].
     */
    suspend fun findAdded(
        showId: MetadataId,
        version: WantedVersionRow,
        qualityProfileId: QualityProfileId?,
        wish: ShowWish,
        requester: Requester,
        second: WantedVersionRow? = null,
    ): AddedShow {
        val present = wantedDao.find(showId)
        val versions = present?.versions.orEmpty()
        // The same one that is found when it's stored.
        val old = versions.filter { it.libraryId == version.libraryId }.minByOrNull { it.createdAt }
        val isTurnedOn = version.isMonitored == true && old?.isMonitored != true
        val changedVersion = when {
            old == null -> version.copy(metadataId = showId)
            isTurnedOn -> old.copy(isMonitored = true, qualityProfileId = qualityProfileId ?: old.qualityProfileId)
            else -> old
        }
        // Adding it again only adds a library, while a download by hand has left everything else open.
        val isUsed = present?.title?.rule != null && versions.any { it.isMonitored == true }
        val takesSettings = !isUsed && versions.isAllVisible(requester.access)
        val title = present?.title ?: WantedTitleRow(showId, addedBy = requester.userId, addedAt = clock.now())
        val (rule, choices) = if (takesSettings) decide(title, wish, requester.userId) else title.rule to MonitoringChange()
        val changedTitle = WantedTitle(
            title = changeRule(title, rule).let { if (takesSettings) it.copy(numbering = wish.numbering ?: it.numbering) else it },
            versions = versions.filter { it.id != old?.id } + listOfNotNull(changedVersion, second),
        )
        return AddedShow(
            title = title,
            version = changedVersion,
            isNewVersion = old == null,
            second = second,
            change = createChange(present, changedTitle, choices, wish.includesMissing),
        )
    }

    private suspend fun decide(
        title: WantedTitleRow,
        wish: ShowWish,
        userId: UserId?,
    ): Pair<MonitoringRule?, MonitoringChange> {
        if (wish.seasons != null) {
            val rule = wish.rule ?: MonitoringRule.NONE
            return rule to chooseOnly(title.metadataId, wish.seasons, rule, userId)
        }
        return (wish.rule ?: title.rule) to MonitoringChange(removesAll = wish.rule != null)
    }

    /** Has to be stored before it's turned on, so that nothing is searched in between. */
    suspend fun store(added: Collection<AddedShow>) {
        val now = clock.now()
        for (show in added) {
            val version = show.version
            if (show.isNewVersion) {
                val stored = wantedDao.add(show.title, version.copy(isMonitored = false, monitoredAt = null))
                // Somebody else can have added the show meanwhile.
                if (stored.id == version.id) {
                    show.second?.let { wantedDao.addVersion(show.title, it.copy(isMonitored = false, monitoredAt = null)) }
                }
            } else {
                wantedDao.changeAll(
                    ids = listOf(version.id),
                    titleIds = emptyList(),
                    isMonitored = null,
                    qualityProfileId = version.qualityProfileId,
                    availability = null,
                    now = now,
                )
            }
        }
        wantedItems.changeShows(added.map { it.change })
    }

    /** @param before null when it isn't wanted yet. @param after with all versions. */
    fun createChange(
        before: WantedTitle?,
        after: WantedTitle,
        choices: MonitoringChange,
        includesMissing: Boolean,
    ): ShowChange {
        val wereOn = before
            ?.versions
            .orEmpty()
            .filter { it.isMonitored == true }
            .map { it.id }
            .toSet()
        val isRuleTurnedOn = after.title.rule in OPEN_RULES && after.title.rule != before?.title?.rule
        val turnedOn = after.versions.filter { it.isMonitored == true && (isRuleTurnedOn || it.id !in wereOn) }
        return ShowChange(after, turnedOn.map { it.id }.toSet(), choices, includesMissing)
    }

    /** New episodes only count from now on when that wasn't chosen before already. */
    fun changeRule(
        title: WantedTitleRow,
        rule: MonitoringRule?,
    ): WantedTitleRow =
        if (rule == title.rule) title else title.copy(rule = rule, ruleSetAt = if (rule == MonitoringRule.NEW) clock.now() else null)

    /**
     * Only these seasons are monitored, and nothing else that was chosen counts anymore. Later seasons follow the [rule].
     */
    suspend fun chooseOnly(
        showId: MetadataId,
        seasons: Set<Int>,
        rule: MonitoringRule?,
        userId: UserId?,
    ): MonitoringChange {
        val episodes = wantedDao.findEpisodes(listOf(showId))
        val present = episodes.mapNotNull { it.season }.toSet()
        checkSeasons(seasons, present)
        val others = if (rule in OPEN_RULES) present - seasons - 0 else emptySet()
        return choose(
            showId = showId,
            episodes = episodes,
            seasons = seasons.associateWith { true } + others.associateWith { false },
            episodeIds = emptyMap(),
            userId = userId,
            removesAll = true,
        )
    }

    /** @param isMonitored null to follow the rule again. */
    suspend fun choose(
        showId: MetadataId,
        seasons: Set<Int>,
        episodeIds: Set<MetadataId>,
        isMonitored: Boolean?,
        userId: UserId?,
    ): MonitoringChange {
        val episodes = wantedDao.findEpisodes(listOf(showId))
        checkSeasons(seasons, episodes.mapNotNull { it.season }.toSet())
        val ids = episodes.mapTo(mutableSetOf()) { it.id }
        if (!ids.containsAll(episodeIds)) throw AcquisitionException(AcquisitionProblem.EPISODES_NOT_FOUND)
        if (isMonitored == null) {
            val ofSeasons = episodes.filter { it.season in seasons }.map { it.id }
            return MonitoringChange(removedSeasons = seasons, removedEpisodes = episodeIds + ofSeasons)
        }
        return choose(
            showId = showId,
            episodes = episodes,
            seasons = seasons.associateWith { isMonitored },
            episodeIds = episodeIds.associateWith { isMonitored },
            userId = userId,
            removesAll = false,
        )
    }

    /** The episodes of a season are stored too, as they can get into other seasons with another order. */
    private suspend fun choose(
        showId: MetadataId,
        episodes: List<WantedEpisode>,
        seasons: Map<Int, Boolean>,
        episodeIds: Map<MetadataId, Boolean>,
        userId: UserId?,
        removesAll: Boolean,
    ): MonitoringChange {
        val now = clock.now()
        val order = wantedDao.findAppliedOrders(listOf(showId))[showId].orEmpty()
        val ofSeasons = episodes.mapNotNull { episode -> seasons[episode.season]?.let { episode.id to it } }
        return MonitoringChange(
            seasons = seasons.map { (season, isMonitored) -> MonitoredSeasonRow(showId, season, order, isMonitored, now, userId) },
            episodes = (ofSeasons.toMap() + episodeIds).map { (id, isMonitored) ->
                MonitoredEpisodeRow(id, showId, isMonitored, now, userId)
            },
            removesAll = removesAll,
        )
    }

    private fun checkSeasons(
        seasons: Set<Int>,
        present: Set<Int>,
    ) {
        if (!present.containsAll(seasons)) throw AcquisitionException(AcquisitionProblem.EPISODES_NOT_FOUND)
    }
}

/**
 * A show that is added to a library, but isn't stored yet.
 *
 * @property title as it is before.
 * @property version as it is afterwards.
 * @property second a new one next to it, null for none.
 */
class AddedShow(
    val title: WantedTitleRow,
    val version: WantedVersionRow,
    val isNewVersion: Boolean,
    val second: WantedVersionRow?,
    val change: ShowChange,
)

/** Rules, choices and the like also apply to the versions that a user can't see. */
internal fun Collection<WantedVersionRow>.isAllVisible(access: ContentAccess): Boolean = all { access.allowsLibrary(it.libraryId) }
