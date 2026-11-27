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
import anystream.presentation.media.summary
import anystream.util.formatReleaseDate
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
        }) { Text(details.overview.ifBlank { "No overview available." }) }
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

    fun List<StreamEncoding>.labels(label: StreamEncoding.() -> String?) = mapNotNull { it.label() }.distinct()
    val audio = streams.filter { it.type == StreamEncodingType.AUDIO }.labels { trackLabel() }
    val subtitles = streams.filter { it.type == StreamEncodingType.SUBTITLE }.labels { languageName(language) }
    val quality = streams.filter { it.type == StreamEncodingType.VIDEO }.labels { quality() }
    val item = details.item
    Aside({
        classes("as-media-facts")
        attr("aria-label", "Title details")
    }) {
        H2 { Text("Details") }
        TagElement<HTMLElement>("dl", {}) {
            MediaFact("Director", item.directors.map { it.person }.distinct()) { PersonLink(it) }
            MediaFact("Creator", item.creators.map { it.person }.distinct()) { PersonLink(it) }
            MediaFact("Writer", item.writers.map { it.person }.distinct()) { PersonLink(it) }
            MediaFact("Genre", item.genres) { GenreLink(it, details) }
            MediaFact(if (details.response is EpisodeResponse) "Aired" else "Release", listOfNotNull(item.releaseDate)) {
                Text(it.formatReleaseDate())
            }
            MediaFact("Rating", listOfNotNull(details.rating?.takeIf(String::isNotBlank))) { Text(it) }
            MediaFact("Network", listOfNotNull(details.extras.network?.takeIf(String::isNotBlank))) { Text(it) }
            MediaFact(
                "Studio",
                item.companies
                    .map { it.name }
                    .distinct()
                    .take(MAX_FACTS),
            ) { Text(it) }
            MediaFact("Quality", quality) { Text(it) }
            MediaFact("Audio", audio.shortened()) { Text(it) }
            MediaFact("Subtitles", subtitles.shortened()) { Text(it) }
        }
    }
}

private const val MAX_FACTS = 6

private fun List<String>.shortened(): List<String> = if (size <= MAX_FACTS) this else take(MAX_FACTS) + "${size - MAX_FACTS} more"

@Composable
private fun <T> MediaFact(
    label: String,
    values: List<T>,
    content: @Composable (T) -> Unit,
) {
    if (values.isEmpty()) return
    Div {
        TagElement<HTMLElement>("dt", {}) { Text(label) }
        TagElement<HTMLElement>("dd", {}) {
            values.forEachIndexed { index, value ->
                if (index > 0) Text(", ")
                content(value)
            }
        }
    }
}

private fun StreamEncoding.trackLabel(): String =
    when (type) {
        StreamEncodingType.VIDEO -> listOfNotNull(
            codecName.uppercase(),
            profile,
            quality(),
            bitRate?.let(::megabits),
        ).joinToString(" · ")

        StreamEncodingType.AUDIO -> AudioTrack(0, codecName, channels, language, title).label

        StreamEncodingType.SUBTITLE -> SubtitleTrack("", codecName, language, title).label
    }

private fun megabits(bitRate: Int) = "${(bitRate / 100_000.0).toInt() / 10.0} Mbps"

/** Trailers, interviews and the like, which are played from here. */
@Composable
internal fun MediaBonusFiles(files: List<BonusFile>) {
    Ul({ classes("as-media-extras") }) {
        files.forEach { file ->
            Li {
                Button({
                    classes("as-media-extra")
                    onClick { playerMediaLinkId.value = file.mediaLinkId }
                }) {
                    MediaIcon("play-circle")
                    Span {
                        B { Text(file.title) }
                        // The space keeps screen readers from joining the words.
                        Text(" ")
                        Span({ classes("as-media-muted") }) { Text(file.summary) }
                    }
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
                        video?.bitRate?.let { Span { Text(megabits(it)) } }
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
                        val label = stream.trackLabel()
                        Div({ classes("as-media-stream") }) {
                            Span({ classes("as-media-muted") }) {
                                Text(
                                    stream.type.name
                                        .lowercase()
                                        .replaceFirstChar(Char::titlecaseChar),
                                )
                            }
                            Span { Text(if (stream.default) "$label · Default" else label) }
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

/** Shown until the title is known, with the place its picture and texts will take. */
@Composable
internal fun MediaPageLoading(label: String) {
    Div({
        classes("as-media-page")
        attr("role", "status")
        attr("aria-label", label)
    }) {
        Section({ classes("as-media-hero") }) {
            MediaBackButton()
            Div({ classes("as-media-hero-content") }) {
                Div({ classes("as-media-poster", "as-media-placeholder") })
                Div({ classes("as-media-heading", "as-media-heading-loading") }) { repeat(4) { Div({ classes("as-skeleton-line") }) } }
            }
        }
    }
}

@Composable
internal fun MediaPageError(
    title: String,
    message: String,
    onRetry: (() -> Unit)?,
) {
    Div({ classes("as-media-page", "as-media-page-plain") }) {
        Section({ classes("as-media-hero") }) {
            MediaBackButton()
            Div({
                classes("as-media-empty")
                attr("role", "alert")
            }) {
                H1 { Text(title) }
                P { Text(message) }
                onRetry?.let {
                    Button({
                        classes("as-btn-secondary")
                        onClick { onRetry() }
                    }) { Text("Try again") }
                }
            }
        }
    }
}
