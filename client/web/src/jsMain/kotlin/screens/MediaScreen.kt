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
import anystream.components.show
import anystream.models.*
import anystream.models.api.*
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.media.toPlayModel
import anystream.state.PlaybackEndEffect
import anystream.state.WatchStates
import anystream.state.rememberWatchStates
import kotlinx.coroutines.CancellationException
import org.jetbrains.compose.web.attributes.selected
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLElement

@Composable
fun MediaScreen(screenModel: MediaScreenModel) {
    when (screenModel) {
        MediaScreenModel.Loading -> {
            MediaPageLoading("Loading media details")
        }

        MediaScreenModel.NotFound -> {
            MediaPageError("This title isn't available", "It was removed or isn't shared with you.", onRetry = null)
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
    LaunchedEffect(model.response) { response = model.response }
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
            if (newSeason != null && seasonId == selectedSeason) loadedSeason = newSeason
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
    val hasEpisodes = response is TvShowResponse || season != null
    val tabs = listOfNotNull("Episodes".takeIf { hasEpisodes }, EXTRAS.takeIf { details.bonusFiles.isNotEmpty() }, PEOPLE, "Files")
    var chosenTab by remember { mutableStateOf(tabs.first()) }
    // The extras can be gone.
    val tab = chosenTab.takeIf(tabs::contains) ?: tabs.first()
    var panel by remember { mutableStateOf<HTMLElement?>(null) }

    fun openFiles() {
        chosenTab = "Files"
        panel?.scrollIntoView()
    }
    val filesResponse = if (hasEpisodes) season else response
    model.playlistPicker?.let { PlaylistPicker(it) }
    model.collectionPicker?.let { CollectionPicker(it) }
    var isEditingDetails by remember { mutableStateOf(false) }
    var isEditingArtwork by remember { mutableStateOf(false) }
    if (isEditingDetails) EditDetailsDialog(id, onChanged = { reloads++ }, onClose = { isEditingDetails = false })
    if (isEditingArtwork) ArtworkDialog(id, onClose = { isEditingArtwork = false })
    model.subtitleFinder?.let { SubtitleFinder(it, model.onSubtitleFinderClosed) }
    model.preparedVersions?.let { PreparedVersionsDialog(it) }
    model.problemForm?.let { ProblemDialog(it) }
    Div({ classes("as-media-page") }) {
        Div({
            classes("as-media-backdrop")
            attr("aria-hidden", "true")
        }) {
            MediaArtwork(details.rootId, "backdrop", "", 1920)
        }
        MediaHero(
            details = details,
            play = play,
            onSelectFile = {
                selectedFile = it
                model.onSelectFile(it)
            },
            isWatched = states[id]?.isWatched == true,
            onWatchedChange = { onWatchedChange(id, details.title, it) },
            isInWatchlist = model.isInWatchlist,
            onWatchlistChange = model.onSetInWatchlist,
            onAddToPlaylist = model.onAddToPlaylist,
            personalRating = model.personalRating,
            onRate = model.onRate,
            onAddToCollection = model.onAddToCollection,
            follow = model.follow,
            onReportProblem = model.onReportProblem,
            options = model.menuOptions,
            onEditDetails = { isEditingDetails = true },
            onEditArtwork = { isEditingArtwork = true },
            shareUrl = model.shareUrl,
            onFiles = ::openFiles,
        )
        Div({ classes("as-media-body") }) {
            Div({
                classes("as-media-primary")
                ref {
                    panel = it
                    onDispose { panel = null }
                }
            }) {
                MediaOverview(details)
                (response as? EpisodeResponse)?.let { MediaEpisodeNavigation(it) }
                Div({
                    classes("as-media-tabs")
                    attr("role", "tablist")
                    attr("aria-label", "Media details")
                }) {
                    tabs.forEachIndexed { index, label ->
                        Button({
                            id("media-tab-$index")
                            classes("as-media-tab")
                            if (tab == label) classes("active")
                            attr("role", "tab")
                            attr("aria-selected", (tab == label).toString())
                            attr("aria-controls", "media-panel")
                            attr("tabindex", if (tab == label) "0" else "-1")
                            onClick { chosenTab = label }
                            onKeyDown { event ->
                                val target = when (event.key) {
                                    "ArrowRight" -> (index + 1) % tabs.size
                                    "ArrowLeft" -> (index + tabs.size - 1) % tabs.size
                                    "Home" -> 0
                                    "End" -> tabs.lastIndex
                                    else -> null
                                }
                                target?.let {
                                    event.preventDefault()
                                    chosenTab = tabs[it]
                                    (kotlinx.browser.document.getElementById("media-tab-$it") as? HTMLElement)?.focus()
                                }
                            }
                        }) { Text(label) }
                    }
                }
                Div({
                    id("media-panel")
                    attr("role", "tabpanel")
                    attr("aria-labelledby", "media-tab-${tabs.indexOf(tab)}")
                    attr("tabindex", "0")
                }) {
                    if (hasEpisodes && (tab == "Episodes" || tab == "Files")) {
                        Div({ classes("as-media-season-picker") }) {
                            if (model.seasons.isNotEmpty()) {
                                Select({
                                    attr("aria-label", "Season")
                                    onChange { selectedSeason = MetadataId(it.value!!) }
                                }) {
                                    model.seasons.forEach { s ->
                                        Option(s.id.value, { if (s.id == selectedSeason) selected() }) { Text(s.name) }
                                    }
                                }
                            }
                            season?.let { SeasonSummary(it, states) }
                            loadedSeason?.takeIf { tab == "Episodes" && it.episodes.isNotEmpty() }?.season?.let { shown ->
                                val isWatched = states[shown.id]?.isWatched == true
                                Button({
                                    classes("as-btn-secondary", "as-media-mark-season")
                                    onClick { onWatchedChange(shown.id, shown.name, !isWatched) }
                                }) {
                                    MediaIcon(if (isWatched) "check-circle-fill" else "check-circle")
                                    Text(if (isWatched) "Mark season as unwatched" else "Mark season as watched")
                                }
                            }
                        }
                    }
                    when (tab) {
                        PEOPLE -> MediaPeople(details)

                        EXTRAS -> MediaBonusFiles(details.bonusFiles)

                        else -> when {
                            seasonFailed -> Div({
                                classes("as-media-empty")
                                attr("role", "alert")
                            }) {
                                P { Text("Couldn't load this season.") }
                                Button({
                                    classes("as-btn-secondary")
                                    onClick { retry++ }
                                }) { Text("Try again") }
                            }

                            selectedSeason != null && season == null -> MediaLoading("Loading season")

                            tab == "Episodes" -> MediaEpisodes(season, states) { episode, isWatched ->
                                onWatchedChange(episode.id, episode.name, isWatched)
                            }

                            else -> MediaFiles(filesResponse, model.menuOptions.isNotEmpty())
                        }
                    }
                }
            }
            MediaFacts(details, filesResponse)
        }
        MediaShelf("Collections", model.collections, key = { it.id.value }) { CollectionCard(it) }
        MediaRelated(details.extras, id, states)
    }
}

private const val PEOPLE = "Cast & crew"
private const val EXTRAS = "Extras"

@Composable
private fun SeasonSummary(
    season: SeasonResponse,
    states: WatchStates,
) {
    val playable = season.episodes.filter { season.mediaLinkMap[it.id]?.canPlay() == true }
    val unwatched = playable.count { states[it.id]?.isWatched != true }
    val missing = season.episodes.size - playable.size
    val parts = listOfNotNull(
        count(season.episodes.size, "episode"),
        when {
            playable.isEmpty() -> null
            unwatched == 0 -> "All watched"
            unwatched < playable.size -> "$unwatched unwatched"
            else -> null
        },
        "$missing unavailable in library".takeIf { missing > 0 },
    )
    Span { Text(parts.joinToString(" · ")) }
}
