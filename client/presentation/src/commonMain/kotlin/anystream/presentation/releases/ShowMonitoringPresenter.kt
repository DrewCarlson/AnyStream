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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.api.MonitoringPreviewException
import anystream.models.MetadataId
import anystream.models.MonitoringRule
import anystream.models.ReleaseNumbering
import anystream.models.TvSeason
import anystream.models.api.MonitoringPreview
import anystream.models.api.UpdateEpisodesBody
import anystream.models.api.UpdateMonitoringBody
import anystream.models.api.UpdateWantedBody
import anystream.models.api.WantedTitleInfo
import anystream.presentation.account.count
import anystream.presentation.core.Presenter
import anystream.presentation.server.acquisitionExplanation
import anystream.presentation.settings.pages.startToFinish
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException

data class ShowMonitoringProps(
    val showId: MetadataId,
    /** Null when nothing is wanted of the show yet. */
    val wanted: WantedTitleInfo?,
    val seasons: List<TvSeason>,
    /** The one that a person wants to monitor, null when it's about the whole show. */
    val season: Int? = null,
    /** They get the same, when a person has selected several shows. */
    val otherShows: List<MetadataId> = emptyList(),
    val onSaved: (EpisodeSelection) -> Unit,
)

class ShowMonitoringModel(
    val episodes: VersionChoice<EpisodeSelection>,
    /** Null unless they are chosen one by one. */
    val seasons: List<SeasonOption>?,
    /** Null when nothing is turned on. */
    val missing: MissingEpisodesModel?,
    /** Whether what was chosen separately stays so, null when there is nothing. */
    val choices: KeptChoices?,
    /** Null as long as nothing is wanted of the show. */
    val numbering: VersionChoice<ReleaseNumbering?>?,
    val canSave: Boolean,
    val isSaving: Boolean,
    val error: String?,
    val onSave: () -> Unit,
)

class KeptChoices(
    /** Like "3 seasons and 2 episodes were chosen separately". */
    val text: String,
    val areKept: Boolean,
    val onSelect: (areKept: Boolean) -> Unit,
)

/** Which episodes of a show that the server has are downloaded by themselves. */
@SingleIn(AppScope::class)
@Inject
class ShowMonitoringPresenter(
    private val client: AnyStreamClient,
) : Presenter<ShowMonitoringProps, ShowMonitoringModel> {
    @Composable
    override fun model(props: ShowMonitoringProps): ShowMonitoringModel {
        val scope = rememberCoroutineScope()
        val wanted = props.wanted
        val isMonitored = wanted?.versions.orEmpty().any { it.isMonitored }
        val hasOtherOrder = wanted?.hasOtherOrder == true
        var selection by remember {
            mutableStateOf(
                // Those of another order have to be chosen again, or something else instead of them.
                if (props.season != null || (hasOtherOrder && props.seasons.isNotEmpty())) {
                    EpisodeSelection.SEASONS
                } else {
                    wanted.toSelection(isMonitored)
                },
            )
        }
        var chosen by remember { mutableStateOf(wanted?.monitoredSeasons.orEmpty() + setOfNotNull(props.season)) }
        var areKept by remember { mutableStateOf(!hasOtherOrder) }
        var numbering by remember { mutableStateOf(wanted?.numbering) }
        var savedNumbering by remember { mutableStateOf(wanted?.numbering) }
        var isSaving by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        val choices = wanted?.choicesText?.takeIf { selection != EpisodeSelection.SEASONS }

        fun body(
            includesMissing: Boolean,
            expected: MonitoringPreview?,
        ): UpdateMonitoringBody {
            val keepsChoices = areKept && choices != null
            val isOn = selection != EpisodeSelection.NONE || (keepsChoices && isMonitored)
            return UpdateMonitoringBody(
                metadataIds = listOf(props.showId) + props.otherShows,
                // Of several versions, those that are off stay so.
                isMonitored = isOn.takeUnless { it && isMonitored },
                rule = selection.rule,
                seasons = chosen.takeIf { selection == EpisodeSelection.SEASONS },
                keepsChoices = keepsChoices || (choices == null && !hasOtherOrder),
                includesMissing = includesMissing,
                expected = expected,
            )
        }
        val turningOn = rememberTurningOn(includesMissing = false)
        val request = body(includesMissing = false, expected = null)
        turningOn.Load(request.takeIf { it.isMonitored != false && !it.isEmpty }) { client.acquisitions.previewMonitoring(it) }

        fun save() {
            if (isSaving) return
            isSaving = true
            error = null
            scope.startToFinish {
                try {
                    if (wanted != null && numbering != savedNumbering) {
                        // Before anything is searched with the old one.
                        client.acquisitions.updateWanted(wanted.metadataId, wanted.withNumbering(numbering))
                        savedNumbering = numbering
                    }
                    val saved = selection
                    client.acquisitions.updateMonitoring(body(turningOn.includesMissing, turningOn.expected))
                    props.onSaved(saved)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: MonitoringPreviewException) {
                    turningOn.show(e.preview)
                    error = PREVIEW_OUTDATED
                } catch (e: Throwable) {
                    error = e.acquisitionExplanation()
                } finally {
                    isSaving = false
                }
            }
        }
        val options = EpisodeSelection.entries.filter { it != EpisodeSelection.SEASONS || props.seasons.isNotEmpty() }
        return ShowMonitoringModel(
            episodes = VersionChoice(options.map { it to it.label }, selection) { selection = it },
            seasons = if (selection == EpisodeSelection.SEASONS) props.seasons.toOptions(chosen) { chosen = it } else null,
            missing = turningOn.toModel(),
            choices = choices?.let { text -> KeptChoices(text, areKept) { areKept = it } },
            numbering = if (wanted?.versions.isNullOrEmpty()) null else numberingChoice(numbering) { numbering = it },
            canSave = !isSaving && turningOn.isReady && !request.isEmpty,
            isSaving = isSaving,
            error = error,
            onSave = ::save,
        )
    }

    /** Seasons were to be chosen, but none is. */
    private val UpdateMonitoringBody.isEmpty: Boolean get() = seasons?.isEmpty() == true

    private fun WantedTitleInfo?.toSelection(isMonitored: Boolean): EpisodeSelection {
        // Whoever opens it wants to turn the show on.
        val rule = this?.rule ?: return EpisodeSelection.ALL
        val seasons = monitoredSeasons
        return when {
            seasons.isNotEmpty() && rule == MonitoringRule.NONE -> EpisodeSelection.SEASONS
            !isMonitored && rule == MonitoringRule.NONE -> EpisodeSelection.ALL
            else -> rule.toSelection()
        }
    }

    private fun WantedTitleInfo.withNumbering(numbering: ReleaseNumbering?): UpdateWantedBody =
        UpdateWantedBody(availability = availability, rule = rule, numbering = numbering, versions = versions)
}

internal val WantedTitleInfo.monitoredSeasons: Set<Int> get() = chosenSeasons.filterValues { it }.keys

private val WantedTitleInfo.choicesText: String?
    get() {
        val parts = listOfNotNull(
            chosenSeasons.size.takeIf { it > 0 }?.let { count(it.toLong(), "season") },
            chosenEpisodeCount.takeIf { it > 0 }?.let { count(it.toLong(), "episode") },
        )
        if (parts.isEmpty()) return null
        val verb = if (chosenSeasons.size + chosenEpisodeCount == 1) "was" else "were"
        return "${parts.joinToString(" and ")} $verb chosen separately"
    }

/** Seasons and episodes of a show that a person wants to monitor. */
data class EpisodeMonitoringProps(
    val showId: MetadataId,
    val seasons: Set<Int> = emptySet(),
    val episodeIds: Set<MetadataId> = emptySet(),
    val onSaved: () -> Unit,
)

class EpisodeMonitoringModel(
    /** False when there was nothing to ask, so that it's done at once. */
    val isAsked: Boolean,
    val missing: MissingEpisodesModel?,
    val canSave: Boolean,
    val error: String?,
    val onSave: () -> Unit,
)

/** Monitors a season or an episode, after telling what has aired already. */
@SingleIn(AppScope::class)
@Inject
class EpisodeMonitoringPresenter(
    private val client: AnyStreamClient,
) : Presenter<EpisodeMonitoringProps, EpisodeMonitoringModel> {
    @Composable
    override fun model(props: EpisodeMonitoringProps): EpisodeMonitoringModel {
        val scope = rememberCoroutineScope()
        var isSaving by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }

        fun body(
            includesMissing: Boolean,
            expected: MonitoringPreview?,
        ) = UpdateEpisodesBody(props.seasons, props.episodeIds, isMonitored = true, includesMissing, expected)

        val turningOn = rememberTurningOn(includesMissing = false)
        turningOn.Load(body(includesMissing = false, expected = null)) { client.acquisitions.previewEpisodes(props.showId, it) }

        fun save() {
            if (isSaving) return
            isSaving = true
            error = null
            scope.startToFinish {
                try {
                    client.acquisitions.updateEpisodes(props.showId, body(turningOn.includesMissing, turningOn.expected))
                    props.onSaved()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: MonitoringPreviewException) {
                    turningOn.show(e.preview)
                    error = PREVIEW_OUTDATED
                } catch (e: Throwable) {
                    error = e.acquisitionExplanation()
                } finally {
                    isSaving = false
                }
            }
        }
        val isAsked = (turningOn.isReady && turningOn.hasQuestion) || error != null
        LaunchedEffect(turningOn.isReady) { if (turningOn.isReady && !turningOn.hasQuestion) save() }
        return EpisodeMonitoringModel(
            isAsked = isAsked,
            missing = turningOn.toModel(),
            canSave = turningOn.isReady && !isSaving,
            error = error,
            onSave = ::save,
        )
    }
}
