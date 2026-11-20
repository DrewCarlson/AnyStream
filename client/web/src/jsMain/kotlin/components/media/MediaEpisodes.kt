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
import anystream.components.LinkedText
import anystream.components.WatchedOverlay
import anystream.models.Episode
import anystream.models.UserMediaState
import anystream.models.api.EpisodeResponse
import anystream.models.api.SeasonResponse
import anystream.models.asFriendlyString
import anystream.playerMediaLinkId
import anystream.state.WatchStates
import anystream.util.formatReleaseDate
import org.jetbrains.compose.web.dom.*
import kotlin.time.Clock
import kotlin.time.Duration

@Composable
internal fun MediaEpisodes(
    season: SeasonResponse?,
    states: WatchStates,
    onWatchedChange: (Episode, Boolean) -> Unit,
) {
    if (season == null || season.episodes.isEmpty()) {
        MediaEmpty("No episodes available.")
        return
    }
    Div({ classes("as-media-episodes") }) {
        season.episodes.sortedBy { it.number }.forEach { episode ->
            MediaEpisode(episode, season, states[episode.id]) { onWatchedChange(episode, it) }
        }
    }
}

@Composable
private fun MediaEpisode(
    episode: Episode,
    season: SeasonResponse,
    state: UserMediaState?,
    onWatchedChange: (Boolean) -> Unit,
) {
    val link = season.mediaLinkMap[episode.id]?.takeIf { it.canPlay() }
    val streams = season.streamEncodings[link?.id].orEmpty()
    val isWatched = state?.isWatched == true
    val progress = state?.progress
    val name = "episode ${episode.number}: ${episode.name}"
    Article({ classes("as-media-episode") }) {
        LinkedText("/media/${episode.id}", attrs = {
            classes("as-media-episode-image")
            attr("aria-label", "Details for ${episode.name}")
        }) {
            MediaArtwork(episode.id, "poster", "", 480)
            WatchedOverlay(state)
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
                streams.video()?.quality()?.let { Span { Text(it) } }
                if (isWatched) Span({ classes("visually-hidden") }) { Text("Watched") }
                if (link == null) {
                    val isUpcoming = episode.airDate?.let { it > Clock.System.now() } == true
                    Span({ classes("as-media-unavailable") }) { Text(if (isUpcoming) "Not aired yet" else "Unavailable in library") }
                }
            }
            P { Text(episode.overview.ifBlank { "No overview available." }) }
        }
        Div({ classes("as-media-episode-actions") }) {
            Button({
                classes("as-media-episode-button")
                if (isWatched) classes("is-active")
                attr("aria-label", "Mark $name as ${if (isWatched) "unwatched" else "watched"}")
                title(if (isWatched) "Mark as unwatched" else "Mark as watched")
                onClick { onWatchedChange(!isWatched) }
            }) { MediaIcon(if (isWatched) "check-circle-fill" else "check-circle") }
            if (link != null) {
                Button({
                    classes("as-media-episode-button", "as-media-episode-play")
                    attr("aria-label", if (progress == null) "Play $name" else "Resume $name")
                    onClick { playerMediaLinkId.value = link.id }
                }) { MediaIcon("play-fill") }
            }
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
