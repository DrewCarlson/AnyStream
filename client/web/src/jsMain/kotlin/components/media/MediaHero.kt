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
import anystream.components.ContextMenuItem
import anystream.components.rememberContextMenuState
import anystream.models.*
import anystream.models.api.EpisodeResponse
import anystream.models.api.SeasonResponse
import anystream.playerMediaLinkId
import anystream.presentation.model.MenuOptionModel
import anystream.state.LocalMediaImageVersions
import app.softwork.routingcompose.Router
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLElement

@Composable
internal fun MediaHero(
    details: MediaDetails,
    playable: MediaLink?,
    playback: PlaybackState?,
    options: List<MenuOptionModel>,
    onFiles: () -> Unit,
) {
    val router = Router.current
    val menu = rememberContextMenuState()
    var anchor by remember { mutableStateOf<HTMLElement?>(null) }
    val item = details.item
    val resume =
        playback?.let { it.position > kotlin.time.Duration.ZERO && it.position < it.runtime && it.mediaLinkId == playable?.id } == true
    val streams = details.response.streamEncodings[playable?.id].orEmpty()
    Section({ classes("as-media-hero") }) {
        Div({ classes("as-media-backdrop") }) { MediaArtwork(details.rootId, "backdrop", "", 1920) }
        Button({
            classes("as-media-back")
            attr("aria-label", "Back")
            onClick {
                if (kotlinx.browser.window.history.length > 1) {
                    kotlinx.browser.window.history
                        .back()
                } else {
                    router.navigate("/home")
                }
            }
        }) { MediaIcon("chevron-left") }
        Div({ classes("as-media-hero-content") }) {
            Div({ classes("as-media-poster") }) { MediaArtwork(details.posterId, "poster", details.title, 600) }
            Div({ classes("as-media-heading") }) {
                Div({ classes("as-media-badges") }) {
                    Span({ classes("as-media-kind") }) { Text(details.label) }
                    streams.video()?.quality()?.let { Span { Text(it) } }
                    details.rating?.takeIf(String::isNotBlank)?.let { Span { Text(it) } }
                }
                if (details.response is EpisodeResponse || details.response is SeasonResponse) {
                    A("/media/${details.rootId}", { classes("as-media-parent") }) { Text(item.contentTitle) }
                }
                H1 { Text(details.title) }
                details.subtitle?.let { P({ classes("as-media-subtitle") }) { Text(it) } }
                details.tagline?.let { P({ classes("as-media-tagline", "as-media-desktop-tagline") }) { Text(it) } }
                Div({ classes("as-media-meta") }) { details.facts.forEach { Span { Text(it) } } }
                Div({ classes("as-media-actions") }) {
                    Button({
                        classes("as-media-play")
                        if (playable == null) disabled()
                        onClick { playerMediaLinkId.value = playable?.id }
                    }) {
                        MediaIcon("play-fill")
                        Text(
                            if (playable == null) {
                                "Unavailable"
                            } else if (resume) {
                                "Resume"
                            } else {
                                "Play"
                            },
                        )
                    }
                    Button({
                        classes("as-media-action")
                        onClick { onFiles() }
                    }) {
                        MediaIcon("file-earmark-play")
                        Span { Text("Files") }
                    }
                    if (options.isNotEmpty()) {
                        Button({
                            classes("as-media-action")
                            attr("aria-label", "More options")
                            attr("aria-haspopup", "menu")
                            attr("aria-expanded", menu.isOpen.toString())
                            ref {
                                anchor = it
                                onDispose { anchor = null }
                            }
                            onClick {
                                anchor?.let { element ->
                                    menu.openFrom(
                                        element,
                                        options.map { option ->
                                            if (option.label == "Fix Match") {
                                                ContextMenuItem.action("Fix match", icon = "bi-search", onClick = {
                                                    if (details.response is anystream.models.api.MovieResponse ||
                                                        details.response is EpisodeResponse
                                                    ) {
                                                        playable?.let { router.navigate("/settings/library/items/${it.id}") } ?: onFiles()
                                                    } else {
                                                        onFiles()
                                                    }
                                                })
                                            } else {
                                                ContextMenuItem.action(option.label, onClick = option.onClick)
                                            }
                                        },
                                    )
                                }
                            }
                        }) {
                            MediaIcon("three-dots")
                            Span { Text("More") }
                        }
                        menu.Render()
                    }
                }
                if (resume) {
                    playback?.let { state ->
                        Div({ classes("as-media-resume") }) {
                            Progress({
                                attr("max", "1")
                                attr("value", state.completedPercent.toString())
                                attr("aria-label", "Playback progress")
                            })
                            Span { Text("${(state.runtime - state.position).asFriendlyString()} left") }
                        }
                    }
                }
                if (playable == null) P({ classes("as-media-availability") }) { Text("No playable file available in your library.") }
            }
        }
    }
}

@Composable
internal fun MediaIcon(name: String) {
    I({
        classes("bi", "bi-$name")
        attr("aria-hidden", "true")
    })
}

@Composable
internal fun MediaArtwork(
    id: MetadataId,
    type: String,
    description: String,
    width: Int,
) {
    val client = LocalAnyStreamClient.current
    val version = LocalMediaImageVersions.current.version(id, ImageType.fromLegacyString(type) ?: ImageType.POSTER)
    val url = client.images.buildImageUrl(type, id, width) + "&t=$version"
    var failed by remember(url) { mutableStateOf(false) }
    if (failed) {
        Div({
            classes("as-media-artwork-fallback")
            attr("role", "img")
            attr("aria-label", description.ifBlank { "No artwork" })
        }) {
            if (type != "backdrop") MediaIcon("film")
        }
    } else {
        Img(url, description) {
            if (type != "backdrop") attr("loading", "lazy")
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
