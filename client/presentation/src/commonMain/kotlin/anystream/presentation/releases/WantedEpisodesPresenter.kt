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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.util.CursorPage
import anystream.client.util.CursorPager
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.WantedState
import anystream.models.WantedVersionId
import anystream.models.api.WANTED_EPISODES_PAGE
import anystream.models.api.WantedCount
import anystream.models.api.WantedEpisodeItem
import anystream.models.api.WantedKey
import anystream.models.api.WantedStatus
import anystream.models.seasonLabel
import anystream.presentation.core.Presenter
import anystream.presentation.server.ServerFeedback
import anystream.presentation.server.details
import anystream.presentation.server.episodeTexts
import anystream.presentation.server.filterLabel
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.launch

data class WantedEpisodesProps(
    val showId: MetadataId,
    val versionId: WantedVersionId,
    val title: String,
    /** Null for all that aren't complete. */
    val state: WantedState?,
    /** Those of the show. The episodes are loaded again when they change. */
    val counts: List<WantedCount>,
    val onChanged: suspend () -> Unit = {},
)

class WantedEpisodesModel(
    /** Null until they are loaded. */
    val seasons: List<WantedSeasonModel>?,
    val hasMore: Boolean,
    val isLoading: Boolean,
    val hasFailed: Boolean,
    val feedback: ServerFeedback,
    val onLoadMore: () -> Unit,
    val onRetry: () -> Unit,
    /** Asked before a suggestion is downloaded, null most of the time. */
    val fileChoice: ReleaseFileChoiceModel? = null,
)

/** The episodes of a season that something is to be said about. */
class WantedSeasonModel(
    val number: Int,
    /** For all of them at once, null for a single one. */
    val all: WantedItemModel?,
    val episodes: List<WantedItemModel>,
)

/** What an opened show of the wanted list has. */
@SingleIn(AppScope::class)
@Inject
class WantedEpisodesPresenter(
    private val client: AnyStreamClient,
) : Presenter<WantedEpisodesProps, WantedEpisodesModel> {
    /** Each state has a list of its own, so that a long show with few missing episodes is loaded at once. */
    private data class Place(
        val state: Int,
        val cursor: String?,
    )

    @Composable
    override fun model(props: WantedEpisodesProps): WantedEpisodesModel {
        val scope = rememberCoroutineScope()
        val current by rememberUpdatedState(props)
        val pager = remember(props.state) { CursorPager<WantedEpisodeItem, Place> { place -> load(current, place ?: Place(0, null)) } }
        var isLoaded by remember(props.state) { mutableStateOf(false) }

        suspend fun refresh() {
            pager.refresh()
            while (pager.state.value.run { hasMore && !failed && items.size < WANTED_EPISODES_PAGE }) pager.loadMore()
            if (!pager.state.value.failed) isLoaded = true
        }
        LaunchedEffect(pager, props.counts) { refresh() }
        val runner = remember(props.state) {
            WantedActions(client, scope) {
                refresh()
                current.onChanged()
            }
        }
        val page by pager.state.collectAsState()
        return WantedEpisodesModel(
            seasons = if (isLoaded) page.items.toSeasons(props, runner) else null,
            hasMore = page.hasMore,
            isLoading = page.loading,
            hasFailed = page.failed,
            feedback = runner.feedback,
            fileChoice = runner.fileChoice,
            onLoadMore = { if (!page.loading) scope.launch { pager.loadMore() } },
            onRetry = { scope.launch { refresh() } },
        )
    }

    private suspend fun load(
        props: WantedEpisodesProps,
        place: Place,
    ): CursorPage<WantedEpisodeItem, Place> {
        val states = listOfNotNull(props.state).ifEmpty {
            props.counts
                .filter { it.count > 0 && (it.state?.filterLabel != null || it.state == WantedState.NEEDS_ATTENTION) }
                .mapNotNull { it.state }
                .sortedBy { FILTER_ORDER.indexOf(it) }
        }
        val state = states.getOrNull(place.state) ?: return CursorPage(emptyList(), null)
        val answer = client.acquisitions.getWantedEpisodes(props.showId, props.versionId, state, cursor = place.cursor)
        val next = when {
            answer.nextCursor != null -> Place(place.state, answer.nextCursor)
            place.state < states.lastIndex -> Place(place.state + 1, null)
            else -> null
        }
        return CursorPage(answer.items, next)
    }

    private fun List<WantedEpisodeItem>.toSeasons(
        props: WantedEpisodesProps,
        runner: WantedActions,
    ): List<WantedSeasonModel> =
        distinctBy { it.id }
            .groupBy { it.season }
            .entries
            // The specials come last, as everywhere.
            .sortedBy { (season) -> if (season == 0) Int.MAX_VALUE else season }
            .map { (season, items) ->
                WantedSeasonModel(
                    number = season,
                    all = if (items.size > 1) items.toGroup(season, props, runner) else null,
                    episodes = items.sortedBy { it.number }.map { it.toModel(props, runner) },
                )
            }

    private fun List<WantedEpisodeItem>.toGroup(
        season: Int,
        props: WantedEpisodesProps,
        runner: WantedActions,
    ): WantedItemModel {
        // The deleted ones stay away.
        val searched = filter { it.status.state in SEARCHED }
        val target = WantedTarget(
            keys = searched.ifEmpty { this }.map { WantedKey(props.versionId, it.id) },
            title = "${props.title} ${seasonLabel(season)}",
            part = ShowPart(props.showId, season),
            episodeCount = searched.size,
        )
        val counts = groupingBy { it.status.state }.eachCount().map { (state, count) -> WantedCount(state, count) }
        return WantedItemModel(
            target = target,
            label = seasonLabel(season),
            year = null,
            status = WantedStatus(state = null),
            details = counts.episodeTexts(),
            actions = listOf(WantedAction.SEARCH).filter { searched.isNotEmpty() } +
                listOf(WantedAction.SHOW_RELEASES, WantedAction.STOP_MONITORING),
            isBusy = target.keys.any { it in runner.busy },
            runner = runner,
        )
    }

    private fun WantedEpisodeItem.toModel(
        props: WantedEpisodesProps,
        runner: WantedActions,
    ): WantedItemModel {
        val key = WantedKey(props.versionId, id)
        return WantedItemModel(
            target = WantedTarget(listOf(key), "${props.title} S$season E$number", ShowPart(props.showId, season, setOf(id))),
            label = listOfNotNull("S$season E$number", title).joinToString(" · "),
            year = null,
            status = status,
            details = status.details(kind = MediaKind.TV),
            actions = status.actions,
            isBusy = key in runner.busy,
            runner = runner,
        )
    }

    private companion object {
        val SEARCHED = setOf(WantedState.MISSING, WantedState.UPGRADE_POSSIBLE, WantedState.SUGGESTED, WantedState.WAITING)
    }
}
