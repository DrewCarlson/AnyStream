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
import anystream.components.LocalToaster
import anystream.components.media.*
import anystream.components.show
import anystream.models.*
import anystream.models.api.*
import anystream.presentation.media.MediaScreenModel
import kotlinx.coroutines.CancellationException
import org.jetbrains.compose.web.attributes.selected
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLElement

@Composable
fun MediaScreen(screenModel: MediaScreenModel) {
    when (screenModel) {
        MediaScreenModel.Loading -> {
            MediaLoading("Loading media details")
        }

        MediaScreenModel.LoadingFailed -> {
            Div({
                classes("as-media-empty")
                attr("role", "alert")
            }) {
                H1 { Text("Couldn't load this title") }
                P { Text("Check your connection and try again.") }
                Button({
                    classes("as-btn-secondary")
                    onClick {
                        kotlinx.browser.window.location
                            .reload()
                    }
                }) { Text("Try again") }
            }
        }

        is MediaScreenModel.Loaded -> {
            val details = remember(screenModel.response) { MediaDetails(screenModel.response) }
            key(details.item.mediaId) { MediaDetailsPage(details, screenModel) }
        }
    }
}

@Composable
private fun MediaDetailsPage(
    details: MediaDetails,
    model: MediaScreenModel.Loaded,
) {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    LaunchedEffect(model.feedback) {
        val feedback = model.feedback ?: return@LaunchedEffect
        toaster.show(feedback, details.title)
        model.onFeedbackShown()
    }
    val seasons = (details.response as? TvShowResponse)?.seasons.orEmpty().sortedBy { it.seasonNumber }
    var selectedSeason by remember { mutableStateOf(seasons.firstOrNull { it.seasonNumber > 0 }?.id ?: seasons.firstOrNull()?.id) }
    var season by remember { mutableStateOf(details.response as? SeasonResponse) }
    var seasonLoading by remember { mutableStateOf(false) }
    var seasonFailed by remember { mutableStateOf(false) }
    var retry by remember { mutableStateOf(0) }
    LaunchedEffect(selectedSeason, retry) {
        val id = selectedSeason ?: return@LaunchedEffect
        season = null
        seasonLoading = true
        seasonFailed = false
        try {
            season = client.library.lookupMedia(id) as SeasonResponse
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            seasonFailed = true
        } finally {
            seasonLoading = false
        }
    }
    val hasEpisodes = details.response is TvShowResponse || details.response is SeasonResponse
    val tabs = listOfNotNull(if (hasEpisodes) "Episodes" else null, "Cast", "Files")
    var tab by remember { mutableStateOf(tabs.first()) }
    var panel by remember { mutableStateOf<HTMLElement?>(null) }

    fun openFiles() {
        tab = "Files"
        panel?.scrollIntoView()
    }
    val filesResponse = if (hasEpisodes) season else details.response
    val playback = details.item.playbackState ?: season?.playbackState
    val playable = details.playable ?: season?.mediaLinks?.firstOrNull { it.id == playback?.mediaLinkId && it.canPlay() }
        ?: season
            ?.episodes
            ?.sortedBy { it.number }
            ?.firstNotNullOfOrNull { season?.mediaLinkMap?.get(it.id)?.takeIf(MediaLink::canPlay) }
    Div({ classes("as-media-page") }) {
        Div({
            classes("as-media-backdrop")
            attr("aria-hidden", "true")
        }) {
            MediaArtwork(details.rootId, "backdrop", "", 1920)
        }
        MediaHero(details, playable, playback, model.menuOptions, onFiles = ::openFiles)
        Div({ classes("as-media-body") }) {
            Div({
                classes("as-media-primary")
                ref {
                    panel = it
                    onDispose { panel = null }
                }
            }) {
                MediaOverview(details)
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
                            onClick { tab = label }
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
                                    tab = tabs[it]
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
                            if (seasons.isNotEmpty()) {
                                Select({
                                    attr("aria-label", "Season")
                                    onChange { selectedSeason = MetadataId(it.value!!) }
                                }) {
                                    seasons.forEach { s ->
                                        Option(s.id.value, { if (s.id == selectedSeason) selected() }) { Text(s.name) }
                                    }
                                }
                            }
                            season?.let { s ->
                                val missing = s.episodes.count { s.mediaLinkMap[it.id]?.canPlay() != true }
                                Span {
                                    Text(
                                        "${s.episodes.size} episodes" +
                                            if (missing > 0) " · $missing unavailable in library" else " · All available",
                                    )
                                }
                            }
                        }
                    }
                    when (tab) {
                        "Cast" -> MediaCast(details.item.cast)

                        else -> when {
                            seasonLoading -> MediaLoading("Loading season")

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

                            tab == "Episodes" -> MediaEpisodes(season)

                            else -> MediaFiles(filesResponse, model.menuOptions.isNotEmpty())
                        }
                    }
                }
            }
            MediaFacts(details, filesResponse)
        }
    }
}
