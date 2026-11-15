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
package anystream.components.media

import androidx.compose.runtime.*
import anystream.LocalAnyStreamClient
import anystream.client.util.text
import anystream.components.LinkedText
import anystream.models.*
import anystream.models.api.*
import anystream.playerMediaLinkId
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLElement
import web.resize.ResizeObserver

@Composable
internal fun MediaOverview(details: MediaDetails) {
    var expanded by remember(details.item.mediaId) { mutableStateOf(false) }
    var canExpand by remember(details.item.mediaId) { mutableStateOf(false) }
    Div({ classes("as-media-overview") }) {
        details.tagline?.let { P({ classes("as-media-tagline") }) { Text(it) } }
        P({
            id("media-summary")
            classes("as-media-summary")
            if (!expanded) classes("is-collapsed")
            ref { element ->
                val observer = ResizeObserver { _, _ ->
                    val lineHeight = kotlinx.browser.window
                        .getComputedStyle(element)
                        .lineHeight
                        .removeSuffix("px")
                        .toDoubleOrNull() ?: 0.0
                    canExpand = element.scrollHeight > lineHeight * 3 + 1
                }
                observer.observe(element.unsafeCast<web.dom.Element>())
                onDispose { observer.disconnect() }
            }
        }) { Text(details.item.overview.ifBlank { "No overview available." }) }
        if (canExpand) {
            Button({
                classes("as-media-summary-toggle")
                attr("aria-expanded", expanded.toString())
                attr("aria-controls", "media-summary")
                onClick { expanded = !expanded }
            }) {
                Text(if (expanded) "Show less" else "Read more")
                MediaIcon(if (expanded) "chevron-up" else "chevron-down")
            }
        }
    }
}

@Composable
internal fun MediaFacts(
    details: MediaDetails,
    response: MediaLookupResponse?,
) {
    val streams = response
        ?.streamEncodings
        ?.values
        ?.flatten()
        .orEmpty()
    val audio = streams.filter { it.type == StreamEncodingType.AUDIO }
    val facts = listOfNotNull(
        details.item.directors
            .map { it.person.name }
            .distinct()
            .takeIf { it.isNotEmpty() }
            ?.let { "Director" to it.joinToString(", ") },
        details.item.creators
            .map { it.person.name }
            .distinct()
            .takeIf { it.isNotEmpty() }
            ?.let { "Creator" to it.joinToString(", ") },
        details.item.genres
            .takeIf { it.isNotEmpty() }
            ?.let { "Genre" to it.joinToString(", ") { it.name } },
        details.item.releaseYear?.let { "Release" to it },
        details.rating?.takeIf(String::isNotBlank)?.let { "Rating" to it },
        details.runtime
            ?.asFriendlyString()
            ?.takeIf(String::isNotBlank)
            ?.let { "Runtime" to it },
        audio
            .map { listOfNotNull(it.codecName.uppercase(), it.channelLayout).joinToString(" · ") }
            .distinct()
            .takeIf { it.isNotEmpty() }
            ?.let { "Audio" to it.joinToString(", ") },
        streams
            .filter { it.type == StreamEncodingType.VIDEO }
            .mapNotNull { it.quality() }
            .distinct()
            .takeIf { it.isNotEmpty() }
            ?.let { "Quality" to it.joinToString(", ") },
    )
    Aside({
        classes("as-media-facts")
        attr("aria-label", "Title details")
    }) {
        H2 { Text("Details") }
        if (facts.isEmpty()) P({ classes("as-media-muted") }) { Text("No additional details available.") }
        TagElement<HTMLElement>("dl", {}) {
            facts.forEach { (label, value) ->
                Div {
                    TagElement<HTMLElement>("dt", {}) { Text(label) }
                    TagElement<HTMLElement>("dd", {}) { Text(value) }
                }
            }
        }
    }
}

@Composable
internal fun MediaCast(credits: List<CastCredit>) {
    val client = LocalAnyStreamClient.current
    if (credits.isEmpty()) {
        MediaEmpty("No cast information available.")
        return
    }
    Div({ classes("as-media-cast") }) {
        credits.forEach { credit ->
            key(credit.person.id, credit.character) {
                var failed by remember { mutableStateOf(false) }
                Div({ classes("as-media-person") }) {
                    Div({ classes("as-media-person-image") }) {
                        if (failed) {
                            Span({ attr("aria-hidden", "true") }) {
                                Text(
                                    credit.person.name
                                        .split(' ')
                                        .mapNotNull { it.firstOrNull()?.toString() }
                                        .take(2)
                                        .joinToString(""),
                                )
                            }
                        } else {
                            Img(client.images.buildImageUrl("people", credit.person.id, 300), credit.person.name) {
                                attr("loading", "lazy")
                                ref { element ->
                                    element.onerror = { _, _, _, _, _ ->
                                        failed = true
                                        null
                                    }
                                    onDispose { element.onerror = null }
                                }
                            }
                        }
                    }
                    Div({ classes("as-media-person-name") }) { Text(credit.person.name) }
                    if (credit.character.isNotBlank()) Div({ classes("as-media-muted") }) { Text("as ${credit.character}") }
                }
            }
        }
    }
}

@Composable
internal fun MediaEpisodes(season: SeasonResponse?) {
    if (season == null || season.episodes.isEmpty()) {
        MediaEmpty("No episodes available.")
        return
    }
    Div({ classes("as-media-episodes") }) {
        season.episodes.sortedBy { it.number }.forEach { episode ->
            val link = season.mediaLinkMap[episode.id]?.takeIf { it.canPlay() }
            val streams = season.streamEncodings[link?.id].orEmpty()
            Article({ classes("as-media-episode") }) {
                LinkedText("/media/${episode.id}", attrs = {
                    classes("as-media-episode-image")
                    attr("aria-label", "Details for ${episode.name}")
                }) {
                    MediaArtwork(episode.id, "poster", "", 480)
                }
                Div({ classes("as-media-episode-copy") }) {
                    H3 { LinkedText("/media/${episode.id}") { Text("${episode.number}. ${episode.name}") } }
                    Div({ classes("as-media-episode-meta") }) {
                        streams
                            .video()
                            ?.duration
                            ?.asFriendlyString()
                            ?.takeIf(String::isNotBlank)
                            ?.let { Span { Text(it) } }
                        streams.video()?.quality()?.let { Span { Text(it) } }
                        if (episode.id in season.watchedEpisodeIds) Span { Text("Watched") }
                        if (link == null) Span({ classes("as-media-unavailable") }) { Text("Unavailable in library") }
                    }
                    P { Text(episode.overview.ifBlank { "No overview available." }) }
                }
                if (link != null) {
                    Button({
                        classes("as-media-episode-play")
                        attr("aria-label", "Play episode ${episode.number}: ${episode.name}")
                        onClick { playerMediaLinkId.value = link.id }
                    }) { MediaIcon("play-fill") }
                }
            }
        }
    }
}

@Composable
internal fun MediaFiles(
    response: MediaLookupResponse?,
    canManage: Boolean,
) {
    val client = LocalAnyStreamClient.current
    val links = response?.mediaLinks.orEmpty().filter { it.descriptor.isMediaFileLink() }
    val problems by produceState(emptyMap<MediaLinkId, List<ItemProblemView>>(), canManage, links.map { it.id }) {
        if (canManage) {
            value = links.associate { link ->
                link.id to runCatching {
                    client.activity
                        .itemDetail(link.id)
                        .summary.problems
                }.getOrDefault(emptyList())
            }
        }
    }
    if (links.isEmpty()) {
        MediaEmpty("No media files in your library for this selection.")
        return
    }
    Div({ classes("as-media-files") }) {
        links.forEach { link ->
            val streams = response?.streamEncodings?.get(link.id).orEmpty()
            val video = streams.video()
            TagElement<HTMLElement>("details", { classes("as-media-file") }) {
                TagElement<HTMLElement>("summary", {}) {
                    Span({
                        classes("as-media-filename")
                        attr("title", link.filename)
                    }) { Text(link.filename) }
                    Span({ classes("as-media-file-summary") }) {
                        if (video?.width != null &&
                            video.height != null
                        ) {
                            Span({ classes("as-media-file-resolution") }) { Text("${video.width}×${video.height}") }
                        }
                        video?.codecName?.let { Span { Text(it.uppercase()) } }
                        video?.bitRate?.let { Span { Text("${(it / 100_000.0).toInt() / 10.0} Mbps") } }
                        link.sizeBytes?.let { Span { Text(it.fileSize()) } }
                    }
                    MediaIcon("chevron-down")
                }
                val problem = problems[link.id].orEmpty().firstOrNull { it.code.needsAttention }
                Div({ classes("as-media-file-details") }) {
                    if (problem != null) {
                        LinkedText("/settings/library/items/${link.id}", attrs = { classes("as-folder-status-problem", "blocking") }) {
                            Text(problem.code.text().title)
                        }
                    }
                    P({ classes("as-media-file-path") }) { Text(link.filePath ?: link.filename) }
                    if (streams.isEmpty()) P { Text("Stream information is not available yet.") }
                    streams.forEach { stream ->
                        Div({ classes("as-media-stream") }) {
                            Span({ classes("as-media-muted") }) {
                                Text(
                                    stream.type.name
                                        .lowercase()
                                        .replaceFirstChar(Char::titlecaseChar),
                                )
                            }
                            Span {
                                Text(
                                    listOfNotNull(
                                        stream.codecName.uppercase(),
                                        stream.language,
                                        stream.channelLayout,
                                        stream.title,
                                    ).filter {
                                        it.isNotBlank()
                                    }.joinToString(" · "),
                                )
                            }
                        }
                    }
                    Div({ classes("as-media-file-actions") }) {
                        if (link.canPlay()) {
                            Button({
                                classes("as-btn-secondary")
                                onClick { playerMediaLinkId.value = link.id }
                            }) {
                                MediaIcon("play-fill")
                                Text("Play this file")
                            }
                        }
                        if (canManage) {
                            LinkedText("/settings/library/items/${link.id}", attrs = { classes("as-btn-secondary") }) {
                                Text("Manage file")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun MediaEmpty(message: String) {
    P({ classes("as-media-empty") }) { Text(message) }
}

@Composable
internal fun MediaLoading(label: String) {
    Div({
        classes("as-media-loading")
        attr("role", "status")
        attr("aria-label", label)
    }) {
        repeat(3) { Div({ classes("as-skeleton-line") }) }
    }
}
