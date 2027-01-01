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
package anystream.components.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.ContextMenuItem
import anystream.components.EmptyState
import anystream.components.ErrorBar
import anystream.components.LinkedText
import anystream.components.OverflowMenu
import anystream.components.SectionHeader
import anystream.components.TextSkeleton
import anystream.components.WatchedButton
import anystream.components.WatchedOverlay
import anystream.models.Episode
import anystream.models.MetadataId
import anystream.models.TvSeason
import anystream.models.UserMediaState
import anystream.models.api.EpisodeResponse
import anystream.models.api.SeasonResponse
import anystream.models.asFriendlyString
import anystream.models.isDisc
import anystream.models.label
import anystream.playerMediaLinkId
import anystream.presentation.media.timeLabel
import anystream.presentation.policies.EpisodeGroupModel
import anystream.presentation.policies.SeasonGroupsModel
import anystream.presentation.server.episodeText
import anystream.presentation.server.text
import anystream.state.WatchStates
import anystream.util.formatReleaseDate
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.selected
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.*
import kotlin.time.Clock
import kotlin.time.Duration

/**
 * The episodes of [season], which is null until it is loaded. [seasons] can be switched, they are empty on the page of
 * a season itself.
 */
@Composable
internal fun MediaEpisodes(
    season: SeasonResponse?,
    seasons: List<TvSeason>,
    selectedSeason: MetadataId?,
    hasFailed: Boolean,
    states: WatchStates,
    downloads: TitleDownloads,
    /** Null when there is nothing to tell. */
    groups: SeasonGroupsModel?,
    onSelectSeason: (MetadataId) -> Unit,
    onWatchedChange: (id: MetadataId, title: String, isWatched: Boolean) -> Unit,
    onRetry: () -> Unit,
) {
    Section({
        classes("as-media-section")
        attr("aria-labelledby", "media-episodes")
    }) {
        SectionHeader(seasons.singleOrNull()?.label ?: "Episodes", titleId = "media-episodes") {
            if (groups != null && season?.episodes?.isNotEmpty() == true) SeasonGroups(groups)
            if (seasons.size > 1) {
                Select({
                    classes("form-select", "as-media-season-select")
                    attr("aria-label", "Season")
                    onChange { onSelectSeason(MetadataId(it.value!!)) }
                }) {
                    seasons.forEach { Option(it.id.value, { if (it.id == selectedSeason) selected() }) { Text(it.label) } }
                }
            }
            // The page of a season has this button at the top.
            season?.takeIf { seasons.isNotEmpty() && it.episodes.isNotEmpty() }?.season?.let { shown ->
                WatchedButton(states[shown.id], shown.label) { onWatchedChange(shown.id, shown.label, it) }
            }
            season?.season?.let { OverflowMenu(downloads.seasonMenu(it.id), label = "More for ${it.label}", tooltip = "More") }
        }
        when {
            hasFailed -> ErrorBar("Couldn't load this season.", onRetry)

            season == null && selectedSeason != null -> EpisodesSkeleton()

            season == null || season.episodes.isEmpty() -> EmptyState("bi-tv", "No episodes yet")

            else -> EpisodeList(season, states, downloads, groups) { episode, isWatched ->
                onWatchedChange(episode.id, episode.name, isWatched)
            }
        }
    }
}

@Composable
private fun EpisodesSkeleton() {
    Div({
        attr("role", "status")
        attr("aria-label", "Loading season")
    }) {
        repeat(4) {
            Div({ classes("as-media-episode") }) {
                Div({ classes("as-media-episode-image", "as-shimmer") })
                TextSkeleton()
            }
        }
    }
}

@Composable
private fun EpisodeList(
    season: SeasonResponse,
    states: WatchStates,
    downloads: TitleDownloads,
    groups: SeasonGroupsModel?,
    onWatchedChange: (Episode, Boolean) -> Unit,
) {
    val onDownload = rememberFileDownload()
    val episodes = season.episodes.sortedBy { it.number }
    var isExpanded by remember(season.season.id) { mutableStateOf(false) }
    val shownCount = shownEpisodes(episodes.size, episodes.indexOfFirst { it.id == season.upNext?.episode?.id })
    P({ classes("as-media-season-summary") }) { Text(season.summary(states)) }
    Div {
        episodes.take(if (isExpanded) episodes.size else shownCount).forEach { episode ->
            key(episode.id) {
                val versions = groups?.versions.orEmpty().mapNotNull { version ->
                    version.episodes[episode.id]?.let { version.label to it }
                }
                MediaEpisode(
                    episode,
                    season,
                    states[episode.id],
                    downloads.episodeMenu(episode.id),
                    season.mediaLinkMap[episode.id]?.takeUnless { it.isDisc }?.let { onDownload?.menuItem(it.id) },
                    versions,
                ) { onWatchedChange(episode, it) }
            }
        }
    }
    if (shownCount < episodes.size) {
        ShowAllButton("Show all ${episodes.size} episodes", isExpanded) { isExpanded = !isExpanded }
    }
}

private const val MAX_EPISODES = 10

/** How many of [total] episodes are shown at first, always with the next one to watch and never hiding only a few. */
internal fun shownEpisodes(
    total: Int,
    upNextIndex: Int,
): Int {
    val count = maxOf(MAX_EPISODES, upNextIndex + 3)
    return if (total <= count + 3) total else count
}

private fun SeasonResponse.summary(states: WatchStates): String {
    val playable = episodes.filter { mediaLinkMap[it.id]?.canPlay() == true }
    val unwatched = playable.count { states[it.id]?.isWatched != true }
    val missing = episodes.size - playable.size
    val current = episodes.mapNotNull { episode -> states[episode.id]?.let { episode.id to it } }.toMap()
    return listOfNotNull(
        count(episodes.size, "episode"),
        when {
            playable.isEmpty() -> null
            unwatched == 0 -> "All watched"
            unwatched < playable.size -> "$unwatched unwatched"
            else -> null
        },
        timeLabel(current),
        "$missing not in your library".takeIf { missing > 0 },
    ).joinToString(" · ")
}

@Composable
private fun MediaEpisode(
    episode: Episode,
    season: SeasonResponse,
    state: UserMediaState?,
    /** Empty for users who can't change what is downloaded. */
    menu: List<List<ContextMenuItem>>,
    /** Null without a file and for users who can't download it. */
    download: ContextMenuItem?,
    /** Of each version that has something to tell, with its label when there are several. */
    groups: List<Pair<String?, EpisodeGroupModel>>,
    onWatchedChange: (Boolean) -> Unit,
) {
    val link = season.mediaLinkMap[episode.id]?.takeIf { it.canPlay() }
    val streams = season.streamEncodings[link?.id].orEmpty()
    val isWatched = state?.isWatched == true
    val progress = state?.progress
    Article({ classes("as-media-episode") }) {
        val still = @Composable {
            MediaArtwork(episode.id, "poster", "", 480)
            WatchedOverlay(state)
        }
        if (link == null) {
            Div({ classes("as-media-episode-image") }) { still() }
        } else {
            Button({
                classes("as-media-episode-image")
                type(ButtonType.Button)
                attr("aria-label", "${if (progress == null) "Play" else "Resume"} episode ${episode.number}: ${episode.name}")
                onClick { playerMediaLinkId.value = link.id }
            }) {
                still()
                MediaIcon("play-fill")
            }
        }
        Div({ classes("as-media-episode-copy") }) {
            H3 { LinkedText("/media/${episode.id}") { Text("${episode.number}. ${episode.name}") } }
            Div({ classes("as-media-episode-meta") }) {
                if (episode.id == season.upNext?.episode?.id) Span({ classes("as-media-up-next") }) { Text("Up next") }
                episode.airDate?.let { Span { Text(it.formatReleaseDate()) } }
                val duration = streams.video()?.duration
                    ?: season.playbackStates.firstOrNull { it.metadataId == episode.id }?.runtime
                duration?.takeIf(Duration::isPositive)?.let {
                    val time = if (progress == null) it else it * (1.0 - progress)
                    val text = time.asFriendlyString().ifBlank { "Less than a minute" }
                    Span { Text(if (progress == null) text else "$text left") }
                }
                if (isWatched) Span({ classes("visually-hidden") }) { Text("Watched") }
                val wanted = season.wanted
                    ?.episodes
                    ?.get(episode.id)
                    ?.episodeText(link != null, season.wanted?.isMonitored)
                if (link == null) {
                    val isUpcoming = episode.airDate?.let { it > Clock.System.now() } == true
                    val download = season.acquisitions[episode.id]?.text()
                    // What it waits for says more than that it waits.
                    if (download != null || groups.none { (_, group) -> group.isPending }) {
                        Span({ classes("as-media-unavailable") }) {
                            Text(download ?: wanted ?: if (isUpcoming) "Not aired yet" else "Not in your library")
                        }
                    }
                } else if (wanted != null && menu.isNotEmpty()) {
                    Span { Text(wanted) }
                }
                groups.forEach { (label, group) ->
                    group.text?.replaceFirstChar(Char::titlecaseChar)?.let { text ->
                        Span({ if (group.isPending) classes("as-text-warning") }) { Text(if (label == null) text else "$label: $text") }
                    }
                }
            }
            if (episode.overview.isNotBlank()) P { Text(episode.overview) }
        }
        Div({ classes("as-media-episode-actions") }) {
            groups.mapNotNull { (label, group) -> group.group?.let { listOfNotNull(label, it).joinToString(" · ") } }.forEach { group ->
                Span({
                    classes("as-label")
                    title("Release group")
                }) { Text(group) }
            }
            WatchedButton(state, "episode ${episode.number}", onWatchedChange)
            OverflowMenu(menu + listOf(listOfNotNull(download)), label = "More for episode ${episode.number}", tooltip = "More")
        }
    }
}

/** Leads to the neighbors of an episode, also when they have no file. */
@Composable
internal fun MediaEpisodeNavigation(response: EpisodeResponse) {
    if (response.previousEpisode == null && response.nextEpisode == null) return
    Nav({
        classes("as-media-neighbors")
        attr("aria-label", "Episodes")
    }) {
        response.previousEpisode?.let { NeighborLink("Previous episode", "arrow-left", it) }
        response.nextEpisode?.let { NeighborLink("Next episode", "arrow-right", it) }
    }
}

@Composable
private fun NeighborLink(
    label: String,
    icon: String,
    episode: Episode,
) {
    LinkedText("/media/${episode.id}", attrs = { classes("as-media-neighbor", "is-$icon") }) {
        MediaIcon(icon)
        Span {
            Span({ classes("as-media-muted") }) { Text(label) }
            Span { Text("S${episode.seasonNumber} E${episode.number} · ${episode.name}") }
        }
    }
}
