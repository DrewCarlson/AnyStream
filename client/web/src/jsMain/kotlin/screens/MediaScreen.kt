/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.screens

import androidx.compose.runtime.*
import anystream.LocalAnyStreamClient
import anystream.components.CollectionCard
import anystream.components.LocalToaster
import anystream.components.MediaShelf
import anystream.components.ProblemDialog
import anystream.components.SubtitleFinder
import anystream.components.media.*
import anystream.components.media.ManagementDialogs
import anystream.components.show
import anystream.models.*
import anystream.models.api.*
import anystream.presentation.core.LastLoaded
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.media.toPlayModel
import anystream.presentation.policies.SeasonGroupPresenter
import anystream.presentation.policies.SeasonGroupProps
import anystream.presentation.requests.TitleStatusPresenter
import anystream.presentation.requests.TitleStatusProps
import anystream.state.PlaybackEndEffect
import anystream.state.rememberWatchStates
import anystream.util.rememberPageVisible
import kotlinx.coroutines.CancellationException
import org.jetbrains.compose.web.dom.*

@Composable
fun MediaScreen(screenModel: MediaScreenModel) {
    when (screenModel) {
        MediaScreenModel.Loading -> {
            MediaHeroSkeleton()
        }

        MediaScreenModel.NotFound -> {
            MediaPageError("This title isn't available", "It was removed, or you don't have access to it.", onRetry = null)
        }

        is MediaScreenModel.LoadingFailed -> {
            MediaPageError("Couldn't load this title", "Check your connection and try again.", screenModel.onRetry)
        }

        is MediaScreenModel.Loaded -> {
            val id = remember(screenModel.response) { MediaDetails(screenModel.response).item.mediaId }
            key(id) { MediaDetailsPage(id, screenModel) }
        }
    }
}

/** The model keeps its first response, which can be outdated when the page is shown again. */
private var lastShown: MediaLookupResponse? = null

@Composable
private fun MediaDetailsPage(
    id: MetadataId,
    model: MediaScreenModel.Loaded,
) {
    val client = LocalAnyStreamClient.current
    var response by remember { mutableStateOf(model.response) }
    val details = remember(response) { MediaDetails(response) }
    val toaster = LocalToaster.current
    LaunchedEffect(model.feedback) {
        val feedback = model.feedback ?: return@LaunchedEffect
        toaster.show(feedback, details.title)
        model.onFeedbackShown()
    }
    var selectedSeason by remember {
        mutableStateOf((response as? TvShowResponse)?.upNext?.episode?.seasonId ?: model.seasons.firstOrNull()?.id)
    }
    var loadedSeason by remember { mutableStateOf<SeasonResponse?>(null) }
    var seasonFailed by remember { mutableStateOf(false) }
    var retry by remember { mutableStateOf(0) }
    val season = response as? SeasonResponse ?: loadedSeason
    LaunchedEffect(selectedSeason, retry) {
        val seasonId = selectedSeason ?: return@LaunchedEffect
        loadedSeason = null
        seasonFailed = false
        try {
            loadedSeason = client.library.lookupMedia(seasonId) as SeasonResponse
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            seasonFailed = true
        }
    }

    var loads by remember { mutableStateOf(0) }

    suspend fun reload() {
        try {
            val seasonId = selectedSeason
            val newSeason = seasonId?.let { client.library.lookupMedia(it) as SeasonResponse }
            response = client.library.lookupMedia(id)
            if (newSeason != null && seasonId == selectedSeason) {
                loadedSeason = newSeason
                seasonFailed = false
            }
            loads++
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // What is shown stays.
        }
    }

    var reloads by remember {
        val isOutdated = lastShown === model.response
        lastShown = model.response
        mutableStateOf(if (isOutdated) 1 else 0)
    }
    LaunchedEffect(reloads) { if (reloads > 0) reload() }
    LaunchedEffect(model.response) {
        if (response === model.response) return@LaunchedEffect
        response = model.response
        // The season can be gone, or have other episodes after a change of their order.
        if (model.seasons.none { it.id == selectedSeason }) selectedSeason = model.seasons.firstOrNull()?.id else reloads++
    }
    PlaybackEndEffect { reloads++ }
    val states = rememberWatchStates(
        states = remember(response, season) { season?.watchStates().orEmpty() + response.watchStates() },
        load = loads to model.response,
        onChanged = { reloads++ },
    )
    val onWatchedChange = { markedId: MetadataId, title: String, isWatched: Boolean ->
        states.setWatched(markedId, title, isWatched, affectedByMark(markedId, response, season))
    }
    var selectedFile by remember { mutableStateOf<MediaLinkId?>(null) }
    val play = response.toPlayModel(selectedFile, states.changed)
    val statusPresenter = remember(client) { TitleStatusPresenter(client) }
    val status = statusPresenter.model(
        TitleStatusProps(
            titleId = id.value,
            response = response,
            season = season,
            canPlay = play != null,
            lastLoaded = remember { LastLoaded() },
            knownRequest = model.earlierRequest,
            isVisible = rememberPageVisible(),
            hasOwnDownloads = true,
            onReload = { reloads++ },
        ),
    )
    val downloads = rememberTitleDownloads(details, selectedSeason, season) { reloads++ }
    val groups = season?.season?.let { shown ->
        remember(client) { SeasonGroupPresenter(client) }.model(
            SeasonGroupProps(details.rootId, shown.seasonNumber, season.wanted?.episodes.orEmpty()),
        )
    }
    val hasEpisodes = response is TvShowResponse || season != null
    model.playlistPicker?.let { PlaylistPicker(it) }
    model.collectionPicker?.let { CollectionPicker(it) }
    ManagementDialogs(model.management)
    model.subtitleFinder?.let { SubtitleFinder(it, model.onSubtitleFinderClosed) }
    model.preparedVersions?.let { PreparedVersionsDialog(it) }
    model.episodeOrders?.let { EpisodeOrdersDialog(it) }
    model.problemForm?.let { ProblemDialog(it) }
    Div({ classes("as-media-page") }) {
        Div({
            classes("as-media-backdrop")
            attr("aria-hidden", "true")
        }) {
            MediaArtwork(details.rootId, "backdrop", "", 1920, model.earlierPictures?.backdropUrl)
        }
        MediaHero(
            details = details,
            model = model,
            play = play,
            watchState = states[id],
            status = status,
            downloads = downloads,
            onWatchedChange = { onWatchedChange(id, details.title, it) },
            onSelectFile = {
                selectedFile = it
                model.onSelectFile(it)
            },
        )
        if (hasEpisodes) {
            MediaEpisodes(
                season = season,
                seasons = model.seasons,
                selectedSeason = selectedSeason,
                hasFailed = seasonFailed,
                states = states,
                downloads = downloads,
                groups = groups,
                onSelectSeason = { selectedSeason = it },
                onWatchedChange = onWatchedChange,
                onRetry = { retry++ },
            )
        }
        (response as? EpisodeResponse)?.let { MediaEpisodeNavigation(it) }
        MediaPeople(details)
        model.scenes?.let { MediaScenes(it) }
        MediaBonusFiles(details.bonusFiles)
        MediaRelated(details.extras, id, states)
        MediaShelf("Collections", model.collections, key = { it.id.value }) { CollectionCard(it) }
        MediaDetailsSection(details, if (hasEpisodes) season else response, canManage = model.menuOptions.isNotEmpty())
    }
}
