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
package anystream.components

import androidx.compose.runtime.*
import androidx.compose.runtime.collectAsState
import anystream.LocalAnyStreamClient
import anystream.models.ImageType
import anystream.models.MetadataId
import anystream.state.LocalMediaImageVersions
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.css.keywords.auto
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.I
import org.jetbrains.compose.web.dom.Img
import org.jetbrains.compose.web.dom.Text
import web.animations.awaitAnimationFrame

private const val EMPTY_IMG = "data:image/gif;base64,R0lGODlhAQABAIAAAP///wAAACH5BAEAAAAALAAAAAABAAEAAAICRAEAOw=="

@Composable
fun PosterCard(
    title: (@Composable () -> Unit)?,
    metadataId: MetadataId?,
    wide: Boolean = false,
    heightAndWidth: Pair<CSSpxValue, CSSpxValue>? = null,
    sizeMultiplier: Float = 1f,
    isAdded: Boolean? = null,
    completedPercent: Float? = null,
    subtitle1: (@Composable () -> Unit)? = null,
    subtitle2: (@Composable () -> Unit)? = null,
    onPlayClicked: (() -> Unit)? = null,
    onBodyClicked: (() -> Unit)? = null,
    buildMenu: (@Composable () -> Unit)? = null,
    classes: List<String>? = null,
) {
    val isMouseOver = remember { mutableStateOf(false) }
    val isMenuVisible = remember { mutableStateOf(false) }
    Div({
        classes("as-poster-card", "d-flex", "flex-column")
        if (wide) classes("as-poster-wide")
        if (classes == null) {
            classes("p-3")
        } else {
            classes(*classes.toTypedArray())
        }
    }) {
        val (posterHeight, posterWidth) = remember(wide, heightAndWidth, sizeMultiplier) {
            heightAndWidth ?: if (wide) {
                (166 * sizeMultiplier).px to (250 * sizeMultiplier).px
            } else {
                (250 * sizeMultiplier).px to (166 * sizeMultiplier).px
            }
        }

        Div({
            classes("card", "movie-card", "border-0", "shadow")
            onMouseEnter {
                isMouseOver.value = true
                it.stopPropagation()
            }
            onMouseLeave {
                isMouseOver.value = false
                it.stopPropagation()
            }
            style {
                backgroundColor(Color.darkgray)
                height(posterHeight)
                width(posterWidth)
                property("clip-path", "inset(0px 0px 0px 0px round 0.4rem)")
            }
        }) {
            val isOverlayVisible by remember {
                derivedStateOf {
                    isMouseOver.value || isMenuVisible.value
                }
            }

            CardOverlay(
                isAdded = isAdded,
                onPlayClicked = onPlayClicked,
                onBodyClicked = onBodyClicked,
                isOverlayVisible = isOverlayVisible,
                onMenuClicked = { isMenuVisible.value = true }
                    .takeUnless { buildMenu == null },
            )

            if (completedPercent != null) {
                val progressBarHeight = 5.px
                Div({
                    classes("position-absolute", "w-100", "fade-in-fast")
                    style {
                        height(progressBarHeight)
                        bottom(0.px)
                        backgroundColor(rgba(0, 0, 0, .6))
                        property("transition", "opacity 0.15s ease-in-out 0s;")
                        if (isOverlayVisible) {
                            opacity(0)
                        }
                        property("z-index", 2)
                    }
                }) {
                    Div({
                        classes("position-absolute")
                        style {
                            height(progressBarHeight)
                            backgroundColor(rgb(255, 8, 28))
                            width((completedPercent * 100).toInt().percent)
                        }
                    })
                }
            }

            val processing by LocalAnyStreamClient.current.notifications.processing
                .collectAsState()
            if (metadataId in processing) {
                Div({
                    classes("as-poster-processing")
                    attr("role", "status")
                    attr("aria-label", "Updating media")
                }) { Text("Updating…") }
            }

            var opacity by remember { mutableStateOf(0) }
            val isInCache = LocalInVirtualScrollCache.current
            val imageVersions = LocalMediaImageVersions.current
            val posterVersion = metadataId
                ?.let { imageVersions.version(it, ImageType.POSTER) }
                ?: 0L
            val posterUrl: String by produceState(EMPTY_IMG, metadataId, isInCache, posterVersion) {
                opacity = 0
                if (isInCache) {
                    value = EMPTY_IMG
                } else {
                    awaitAnimationFrame()
                    val versionParam = if (posterVersion > 0L) "&t=$posterVersion" else ""
                    value = "/api/image/${metadataId?.value}/poster.jpg?width=300$versionParam"
                }
            }
            Div({ classes("bg-dark-translucent", "h-100", "w-100") }) {
                if (posterUrl == EMPTY_IMG) {
                    Img(EMPTY_IMG) { classes("h-100", "w-100") }
                } else {
                    Img(src = posterUrl) {
                        classes("fade-in", "h-100", "w-100")
                        attr("loading", "lazy")
                        attr("decoding", "async")
                        style {
                            opacity(opacity)
                            backgroundColor(Color.transparent)
                        }
                        ref { ref ->
                            ref.onload = {
                                opacity = 1
                                null
                            }
                            onDispose {
                                ref.onload = null
                            }
                        }
                    }
                }
            }
        }

        Div({
            classes("as-poster-caption", "d-flex", "flex-column")
            style {
                width(posterWidth)
                overflow("hidden")
                whiteSpace("nowrap")
            }
        }) {
            title?.invoke()
            subtitle1?.invoke()
            subtitle2?.invoke()
        }
    }
}

@Composable
private fun CardOverlay(
    isAdded: Boolean?,
    isOverlayVisible: Boolean,
    onPlayClicked: (() -> Unit)? = null,
    onBodyClicked: (() -> Unit)? = null,
    onMenuClicked: (() -> Unit)? = null,
) {
    Div({
        classes("position-absolute", "h-100", "w-100")
        style {
            property("cursor", "pointer")
            property("z-index", 1)
            opacity(if (isOverlayVisible) 1 else 0)
            property("transition", "opacity 0.15s ease-in-out")
        }
        onClick {
            it.stopPropagation()
            onBodyClicked?.invoke()
        }
    }) {
        Div({
            classes(
                "d-flex",
                "flex-column",
                "justify-content-between",
                "align-items-center",
                "position-absolute",
                "h-100",
                "w-100",
                "p-3",
            )
            classes("border", "border-white")
            style {
                property("z-index", 3)
                borderRadius(0.4.cssRem)
            }
        }) {
            val isPlaySelected = remember { mutableStateOf(onPlayClicked == null) }
            LaunchedEffect(onPlayClicked) {
                isPlaySelected.value = onPlayClicked == null
            }
            I({
                classes("d-flex", "align-self-end", "bi", "bi-three-dots-vertical")
                style {
                    fontSize(22.px)
                    color(rgb(255, 255, 255))
                    if (onMenuClicked == null) {
                        opacity(0)
                    }
                }
                if (onMenuClicked != null) {
                    onClick {
                        it.stopPropagation()
                        onMenuClicked()
                    }
                }
            })
            Div({
                classes("d-flex")
                if (onPlayClicked != null) {
                    onMouseEnter {
                        isPlaySelected.value = true
                        it.stopPropagation()
                    }
                    onMouseLeave {
                        isPlaySelected.value = false
                        it.stopPropagation()
                    }
                    onClick {
                        it.stopPropagation()
                        onPlayClicked()
                    }
                }
            }) {
                I({
                    classes("bi", if (isPlaySelected.value) "bi-play-circle-fill" else "bi-play-circle")
                    style {
                        property("margin", auto)
                        fontSize(48.px)
                        color(rgb(255, 255, 255))
                    }
                })
            }
            Div({ classes("d-flex", "align-self-end") }) {
                I({
                    classes("bi", if (isAdded == true) "bi-check-lg" else "bi-plus-lg")
                    style {
                        color(rgb(255, 255, 255))
                        if (isAdded == null) {
                            opacity(0)
                        }
                    }
                })
            }
        }

        Div({
            classes("position-absolute")
            classes("h-100", "w-100")
            style {
                backgroundColor(rgb(0, 0, 0))
                property("z-index", 2)
                opacity(.7)
            }
        })
    }
}
