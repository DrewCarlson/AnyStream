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
import anystream.components.ErrorState
import anystream.components.LinkedText
import anystream.components.SectionHeader
import anystream.models.*
import anystream.models.api.*
import anystream.playerMediaLinkId
import anystream.presentation.media.TrackModel
import anystream.presentation.media.findVoiceSource
import anystream.presentation.media.firstTracks
import anystream.presentation.media.summary
import anystream.presentation.media.toTracks
import anystream.screens.settings.fileAddress
import anystream.util.formatReleaseDate
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLElement
import web.resize.ResizeObserver

@Composable
internal fun MediaSummary(details: MediaDetails) {
    if (details.tagline == null && details.overview.isBlank()) return
    var expanded by remember(details.item.mediaId) { mutableStateOf(false) }
    var canExpand by remember(details.item.mediaId) { mutableStateOf(false) }
    Div({ classes("as-media-overview") }) {
        details.tagline?.let { P({ classes("as-media-tagline") }) { Text(it) } }
        if (details.overview.isBlank()) return@Div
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
        }) { Text(details.overview) }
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

/** Who made it, and last what is known about the files of [response]. */
@Composable
internal fun MediaDetailsSection(
    details: MediaDetails,
    response: MediaLookupResponse?,
    canManage: Boolean,
) {
    val facts = findFacts(details, response)
    val links = response?.mediaLinks.orEmpty().filter { it.descriptor.isMediaFileLink() }
    if (facts.isEmpty() && links.isEmpty()) return
    Section({
        classes("as-media-section")
        attr("aria-labelledby", "media-details")
    }) {
        SectionHeader("Details", titleId = "media-details")
        if (facts.isNotEmpty()) {
            TagElement<HTMLElement>("dl", { classes("as-media-facts") }) {
                facts.forEach { fact -> key(fact.label) { FactView(fact) } }
            }
        }
        if (response != null && links.isNotEmpty()) MediaFiles(response, links, canManage)
    }
}

private class MediaFact(
    val label: String,
    val values: List<@Composable () -> Unit>,
)

@Composable
private fun FactView(fact: MediaFact) {
    var showsAll by remember { mutableStateOf(false) }
    val hiddenCount = (fact.values.size - MAX_FACTS).takeIf { it > 1 } ?: 0
    Div {
        TagElement<HTMLElement>("dt", {}) { Text(fact.label) }
        TagElement<HTMLElement>("dd", {}) {
            (if (showsAll) fact.values else fact.values.dropLast(hiddenCount)).forEachIndexed { index, value ->
                if (index > 0) Text(", ")
                value()
            }
            if (hiddenCount > 0) {
                Text(" ")
                Button({
                    classes("as-media-more")
                    type(ButtonType.Button)
                    attr("aria-expanded", showsAll.toString())
                    onClick { showsAll = !showsAll }
                }) { Text(if (showsAll) "Show fewer" else "$hiddenCount more") }
            }
        }
    }
}

private fun findFacts(
    details: MediaDetails,
    response: MediaLookupResponse?,
): List<MediaFact> {
    val streams = response
        ?.streamEncodings
        ?.values
        ?.flatten()
        .orEmpty()

    fun labels(
        type: StreamEncodingType,
        label: StreamEncoding.() -> String?,
    ) = streams.filter { it.type == type }.mapNotNull { it.label() }.distinct()

    fun people(people: List<Person>): List<@Composable () -> Unit> = people.distinct().map { person -> @Composable { PersonLink(person) } }

    fun texts(texts: List<String?>): List<@Composable () -> Unit> =
        texts
            .filterNotNull()
            .filter(String::isNotBlank)
            .distinct()
            .map { text -> @Composable { Text(text) } }
    val item = details.item
    return listOf(
        MediaFact("Director", people(item.directors.map { it.person })),
        MediaFact("Creator", people(item.creators.map { it.person })),
        MediaFact("Writer", people(item.writers.map { it.person })),
        MediaFact("Original title", texts(listOf(details.originalTitle))),
        MediaFact(
            if (details.response is EpisodeResponse) "Air date" else "Release date",
            texts(listOf(item.releaseDate?.formatReleaseDate())),
        ),
        MediaFact("Network", texts(listOf(details.extras.network))),
        MediaFact("Studio", texts(item.companies.map { it.name })),
        MediaFact("Quality", texts(labels(StreamEncodingType.VIDEO) { quality() })),
        MediaFact("Audio", texts(labels(StreamEncodingType.AUDIO) { languageName(language) })),
        MediaFact("Episode order", details.orderSources.map { source -> @Composable { OrderSourceLink(source) } }),
        MediaFact("Cast", listOfNotNull(item.cast.findVoiceSource()).map { source -> @Composable { OrderSourceLink(source) } }),
        MediaFact("Subtitles", texts(labels(StreamEncodingType.SUBTITLE) { languageName(language) })),
    ).filter { it.values.isNotEmpty() }
}

private const val MAX_FACTS = 6

private fun megabits(bitRate: Int) = "${(bitRate / 100_000.0).toInt() / 10.0} Mbps"

/** Trailers, interviews and the like, which are played from here. */
@Composable
internal fun MediaBonusFiles(files: List<BonusFile>) {
    if (files.isEmpty()) return
    Section({
        classes("as-media-section")
        attr("aria-labelledby", "media-extras")
    }) {
        SectionHeader("Extras", titleId = "media-extras")
        BonusFileList(files)
    }
}

@Composable
private fun BonusFileList(files: List<BonusFile>) {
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

private const val MAX_FILES = 3

@Composable
private fun MediaFiles(
    response: MediaLookupResponse,
    allLinks: List<MediaLink>,
    canManage: Boolean,
) {
    val client = LocalAnyStreamClient.current
    var isExpanded by remember { mutableStateOf(false) }
    val links = if (isExpanded) allLinks else allLinks.take(MAX_FILES)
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
    H3({ classes("as-media-files-title") }) { Text("Files") }
    Div({ classes("as-media-files") }) {
        links.forEach { link ->
            val streams = response.streamEncodings[link.id].orEmpty()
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
                        LinkedText(fileAddress(link.id.value), attrs = { classes("as-folder-status-problem", "blocking") }) {
                            Text(problem.code.text().title)
                        }
                    }
                    P({ classes("as-media-file-path") }) { Text(link.filePath ?: link.filename) }
                    if (streams.isEmpty()) P { Text("File details aren't available yet.") }
                    MediaTracks("Video", streams.toTracks(StreamEncodingType.VIDEO))
                    MediaTracks("Audio", streams.toTracks(StreamEncodingType.AUDIO))
                    MediaTracks("Subtitles", streams.toTracks(StreamEncodingType.SUBTITLE))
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
                            LinkedText(fileAddress(link.id.value), attrs = { classes("as-btn-secondary") }) {
                                Text("Manage file")
                            }
                        }
                    }
                }
            }
        }
    }
    if (allLinks.size > MAX_FILES) ShowAllButton("Show all ${allLinks.size} files", isExpanded) { isExpanded = !isExpanded }
}

/** The tracks of one kind in a file, the first of them when there are many. */
@Composable
internal fun MediaTracks(
    label: String,
    tracks: List<TrackModel>,
) {
    if (tracks.isEmpty()) return
    var showsAll by remember { mutableStateOf(false) }
    val first = tracks.firstTracks()
    Div({ classes("as-media-tracks") }) {
        Span({ classes("as-media-muted") }) { Text(if (tracks.size == 1) label else "$label · ${tracks.size}") }
        Div {
            Ul({ attr("aria-label", label) }) {
                (if (showsAll) tracks else first).forEach { track ->
                    Li {
                        Span { Text(track.name) }
                        if (track.details.isNotEmpty()) {
                            // The space keeps screen readers from joining the words.
                            Text(" ")
                            Span({
                                classes("as-media-muted")
                                attr("title", track.details)
                            }) { Text(track.details) }
                        }
                    }
                }
            }
            if (first.size < tracks.size) ShowAllButton("Show all ${tracks.size}", showsAll) { showsAll = !showsAll }
        }
    }
}

/** Below a list that is cut off. It stays after it was pressed, so that the keyboard keeps its place. */
@Composable
internal fun ShowAllButton(
    label: String,
    isExpanded: Boolean,
    onClick: () -> Unit,
) {
    Button({
        classes("as-btn-secondary", "as-media-show-all")
        type(ButtonType.Button)
        attr("aria-expanded", isExpanded.toString())
        onClick { onClick() }
    }) { Text(if (isExpanded) "Show fewer" else label) }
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
                Div({ classes("as-media-poster", "as-shimmer") })
                Div({ classes("as-media-heading", "as-media-heading-loading") }) { repeat(4) { Div({ classes("as-skeleton-line") }) } }
            }
        }
    }
}

@Composable
internal fun MediaPageError(
    title: String,
    message: String?,
    onRetry: (() -> Unit)?,
) {
    Div({ classes("as-media-page", "as-media-page-plain") }) {
        Section({ classes("as-media-hero") }) {
            MediaBackButton()
            ErrorState(title, message, onRetry)
        }
    }
}
