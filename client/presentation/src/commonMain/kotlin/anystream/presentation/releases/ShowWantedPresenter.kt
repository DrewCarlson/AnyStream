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
package anystream.presentation.releases

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import anystream.client.AnyStreamClient
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.MonitoringRule
import anystream.models.WantedState
import anystream.models.api.SeasonWanted
import anystream.models.api.ShowWanted
import anystream.models.api.WantedCount
import anystream.models.api.WantedKey
import anystream.models.api.WantedStatus
import anystream.models.api.WantedTitleInfo
import anystream.models.seasonLabel
import anystream.presentation.account.count
import anystream.presentation.core.Presenter
import anystream.presentation.newepisodes.toNextEpisodeLabel
import anystream.presentation.server.ServerFeedback
import anystream.presentation.server.details
import anystream.presentation.server.episodeTexts
import anystream.presentation.server.managedText
import anystream.presentation.settings.things.currentZone
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock

data class ShowWantedProps(
    val showId: MetadataId,
    /** Of the show. */
    val title: String,
    /** Null until it's known, when nothing is wanted of the show, and for users who can't change it. */
    val wanted: WantedTitleInfo?,
    /** Only on the page of the show. */
    val show: ShowWanted? = null,
    /** The one whose episodes are on the page. */
    val season: ShownSeason? = null,
    val episodes: List<ShownEpisode> = emptyList(),
    val onChanged: suspend () -> Unit,
)

data class ShownSeason(
    val id: MetadataId,
    val number: Int,
    val wanted: SeasonWanted?,
)

data class ShownEpisode(
    val id: MetadataId,
    val season: Int,
    val number: Int,
    val status: WantedStatus?,
    /** The present one. */
    val file: MediaLinkId?,
)

/** What a person has to decide about a show. */
enum class ShowNotice(
    val text: String,
    val action: String,
) {
    OTHER_ORDER("The order of the seasons has changed. Choose the seasons again.", "Choose seasons"),
    NAMESAKE("There are several shows with this name.", "These releases are right"),
}

class ShowWantedModel(
    /** Like "All episodes", "3 episodes missing" and "Next episode on Friday". Empty when there is nothing to say. */
    val details: List<String>,
    val notices: List<ShowNotice>,
    /** Whether a person can choose what is monitored, which another program does otherwise. */
    val canChange: Boolean,
    val isMonitored: Boolean,
    val isBusy: Boolean,
    val onStopMonitoring: () -> Unit,
    /** The answer to [ShowNotice.NAMESAKE]. */
    val onAcceptName: () -> Unit,
    /** Null when nothing can be done with it. */
    val season: SeasonActionsModel?,
    val episodes: Map<MetadataId, WantedItemModel>,
    val feedback: ServerFeedback,
    /** Asked before a suggestion is downloaded, null most of the time. */
    val fileChoice: ReleaseFileChoiceModel? = null,
)

class SeasonActionsModel(
    val number: Int,
    /** Its counts have the deleted episodes, which stay away. */
    val item: WantedItemModel,
)

/** What the pages of a show, its seasons and episodes tell about their monitoring. */
@SingleIn(AppScope::class)
@Inject
class ShowWantedPresenter(
    private val client: AnyStreamClient,
) : Presenter<ShowWantedProps, ShowWantedModel> {
    @Composable
    override fun model(props: ShowWantedProps): ShowWantedModel {
        val scope = rememberCoroutineScope()
        val current = rememberUpdatedState(props)
        val runner = remember { WantedActions(client, scope) { current.value.onChanged() } }
        val versions = props.wanted
            ?.versions
            .orEmpty()
            .filter { it.id != null }
        val managedBy = versions.firstNotNullOfOrNull { it.managedBy }
        val monitored = versions.filter { it.isMonitored && it.managedBy == null }
        // One that a person chooses releases for can still be off.
        val keys = monitored.ifEmpty { versions }.map { version -> { id: MetadataId -> WantedKey(checkNotNull(version.id), id) } }
        val showKey = keys.firstOrNull()?.invoke(props.showId)
        val canChange = props.wanted != null && managedBy == null

        fun item(
            target: WantedTarget,
            status: WantedStatus,
            actions: List<WantedAction>,
            file: MediaLinkId? = null,
            counts: List<WantedCount> = emptyList(),
        ) = WantedItemModel(
            target = target,
            year = null,
            status = status,
            details = status.details(managedBy, kind = MediaKind.TV),
            actions = actions,
            isBusy = target.key in runner.busy,
            runner = runner,
            counts = counts,
            file = file,
        )
        val season = props.season?.takeIf { canChange && keys.isNotEmpty() }?.let { season ->
            val target = WantedTarget(
                keys = keys.map { it(season.id) },
                title = "${props.title} ${seasonLabel(season.number)}",
                part = ShowPart(props.showId, season.number),
                episodeCount = season.wanted
                    ?.episodes
                    ?.size
                    ?.takeIf { it > 0 },
            )
            val goneCount = season.wanted?.goneCount ?: 0
            val actions = season.actions(isShowMonitored = monitored.isNotEmpty(), goneCount)
            val counts = listOf(WantedCount(WantedState.FILE_GONE, goneCount)).filter { it.count > 0 }
            SeasonActionsModel(season.number, item(target, WantedStatus(state = null), actions, counts = counts))
        }
        val episodes = props.episodes.filter { it.status != null && keys.isNotEmpty() }.associate { episode ->
            val status = checkNotNull(episode.status)
            val target = WantedTarget(
                keys = keys.map { it(episode.id) },
                title = "${props.title} S${episode.season} E${episode.number}",
                part = ShowPart(props.showId, episode.season, setOf(episode.id)),
            )
            val actions = if (canChange && monitored.isNotEmpty()) {
                status.episodeActions(episode.file, hasSeveralVersions = keys.size > 1)
            } else {
                emptyList()
            }
            episode.id to item(target, status, actions, episode.file)
        }
        return ShowWantedModel(
            details = props.describe(managedBy, monitored.isNotEmpty()),
            notices = listOfNotNull(
                ShowNotice.OTHER_ORDER.takeIf { canChange && props.wanted.hasOtherOrder },
                ShowNotice.NAMESAKE.takeIf { canChange && props.wanted.hasNamesake },
            ),
            canChange = canChange,
            isMonitored = monitored.isNotEmpty(),
            isBusy = showKey in runner.busy,
            onStopMonitoring = {
                if (monitored.isNotEmpty()) {
                    val target = WantedTarget(
                        keys = monitored.map { WantedKey(checkNotNull(it.id), props.showId) },
                        title = props.title,
                        part = ShowPart(props.showId),
                    )
                    runner.run(WantedAction.STOP_MONITORING, target, WantedStatus(state = null))
                }
            },
            onAcceptName = { showKey?.let { runner.acceptName(it, props.title) } },
            season = season,
            episodes = episodes,
            feedback = runner.feedback,
            fileChoice = runner.fileChoice,
        )
    }

    private fun ShownSeason.actions(
        isShowMonitored: Boolean,
        goneCount: Int,
    ): List<WantedAction> =
        listOfNotNull(
            WantedAction.SEARCH.takeIf { isShowMonitored },
            WantedAction.SHOW_RELEASES,
            WantedAction.DOWNLOAD_AGAIN.takeIf { isShowMonitored && goneCount > 0 },
            WantedAction.MONITOR.takeIf { !isShowMonitored || wanted?.isMonitored != true },
            WantedAction.STOP_MONITORING.takeIf { isShowMonitored && wanted != null && wanted.isMonitored != false },
        )

    private fun ShowWantedProps.describe(
        managedBy: String?,
        isMonitored: Boolean,
    ): List<String> {
        if (wanted == null) return emptyList()
        if (managedBy != null) return listOf(managedText(managedBy, MediaKind.TV))
        val rule = ruleText(isMonitored) ?: return emptyList()
        if (!isMonitored) return listOf(rule)
        val today = Clock.System
            .now()
            .toLocalDateTime(currentZone())
            .date
        val counts = show?.counts.orEmpty().filter { it.state in SHOWN_COUNTS }
        return listOf(rule) + counts.episodeTexts() + listOfNotNull(show?.nextAirDate?.toNextEpisodeLabel(today))
    }

    /** Null when nobody has ever decided it. */
    private fun ShowWantedProps.ruleText(isMonitored: Boolean): String? {
        val rule = wanted?.rule
        val seasons = wanted?.monitoredSeasons.orEmpty()
        return when {
            rule == null && !isMonitored -> null
            !isMonitored -> "Not monitored"
            rule == MonitoringRule.ALL -> "All episodes"
            rule == MonitoringRule.NEW -> "New episodes"
            seasons.size == 1 -> seasonLabel(seasons.single())
            seasons.isNotEmpty() -> count(seasons.size.toLong(), "season")
            (wanted?.chosenEpisodeCount ?: 0) > 0 -> "Chosen episodes"
            else -> "Not monitored"
        }
    }

    private companion object {
        /** The others are in the list of episodes, or need nothing. */
        val SHOWN_COUNTS = setOf(
            WantedState.MISSING,
            WantedState.SUGGESTED,
            WantedState.WAITING,
            WantedState.NEEDS_ATTENTION,
            WantedState.FILE_UNCLEAR,
        )
    }
}
