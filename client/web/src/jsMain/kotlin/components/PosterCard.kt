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
import anystream.LocalAnyStreamClient
import anystream.components.activity.BiIcon
import anystream.models.ImageType
import anystream.models.MetadataId
import anystream.models.UserMediaState
import anystream.models.asFriendlyString
import anystream.presentation.media.MediaCardModel
import anystream.state.LocalMediaImageVersions
import anystream.state.WatchStates
import app.softwork.routingcompose.Router
import org.jetbrains.compose.web.css.percent
import org.jetbrains.compose.web.css.width
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLAnchorElement
import org.w3c.dom.HTMLElement
import kotlin.time.Duration.Companion.minutes

internal data class CardImage(
    val id: MetadataId,
    val type: ImageType = ImageType.POSTER,
)

/**
 * A title with its artwork. [images] are tried in order until one exists,
 * and [menuItems] are shown by [menu], which the screen has to render.
 */
@Composable
internal fun PosterCard(
    title: String,
    url: String,
    images: List<CardImage>,
    menu: ContextMenuState,
    titleUrl: String = url,
    subtitle: String? = null,
    detail: String? = null,
    state: UserMediaState? = null,
    progress: Float? = state?.progress,
    isWide: Boolean = false,
    isSquare: Boolean = false,
    isCurrent: Boolean = false,
    icon: String = if (isSquare) "bi-music-note-beamed" else "bi-film",
    /** Describes [state] and [progress]. */
    status: String? = watchedStatus(state, progress),
    onPlay: (() -> Unit)? = null,
    menuItems: List<ContextMenuItem> = emptyList(),
) {
    Article({
        classes("as-poster-card")
        if (isWide) classes("as-poster-wide")
        if (isSquare) classes("as-poster-square")
    }) {
        Div({ classes("as-poster") }) {
            CardLink(url, {
                classes("as-poster-link")
                if (isCurrent) attr("aria-current", "page")
                attr("aria-label", listOfNotNull(title, subtitle, detail, status).joinToString(", "))
            }) {
                PosterImage(images, title, if (isWide) 480 else 300, icon = icon)
            }
            WatchedOverlay(state, progress, status)
            val processing by LocalAnyStreamClient.current.notifications.processing
                .collectAsState()
            if (images.any { it.id in processing }) {
                Div({
                    classes("as-poster-processing")
                    attr("role", "status")
                    attr("aria-label", "Updating media")
                }) { Text("Updating…") }
            }
            if (onPlay != null) {
                Button({
                    classes("as-poster-play")
                    attr("type", "button")
                    attr("aria-label", "Play $title")
                    onClick { onPlay() }
                }) { BiIcon("bi-play-fill") }
            }
            if (menuItems.isNotEmpty()) CardMenuButton(title, menu, menuItems)
        }
        // The artwork is the link for the keyboard, a second stop with the same target is only in the way.
        Div({ classes("as-poster-caption") }) {
            CardLink(titleUrl, {
                classes("as-poster-title")
                attr("title", title)
                attr("tabindex", "-1")
            }) { Text(title) }
            if (subtitle != null) {
                Div({
                    classes("as-poster-subtitle")
                    attr("title", subtitle)
                }) { Text(subtitle) }
            }
            if (detail != null) Div({ classes("as-poster-subtitle") }) { Text(detail) }
        }
    }
}

private fun watchedStatus(
    state: UserMediaState?,
    progress: Float?,
): String? =
    when {
        progress != null -> "${(progress * 100).toInt()}% watched"
        state?.isWatched == true -> "Watched"
        else -> state?.unwatchedCount?.let { if (it == 1) "1 unwatched episode" else "$it unwatched episodes" }
    }

@Composable
internal fun CardLink(
    url: String,
    attrs: AttrBuilderContext<HTMLAnchorElement>,
    afterClick: () -> Unit = {},
    content: @Composable () -> Unit,
) {
    val router = Router.current
    A(url, {
        attrs()
        navigateOnClick(router, url, afterClick)
    }) { content() }
}

@Composable
private fun CardMenuButton(
    title: String,
    menu: ContextMenuState,
    items: List<ContextMenuItem>,
) {
    var button by remember { mutableStateOf<HTMLElement?>(null) }
    Button({
        classes("as-poster-menu")
        attr("type", "button")
        attr("aria-label", "More options for $title")
        attr("aria-haspopup", "menu")
        attr("aria-expanded", menu.isOpenFrom(button).toString())
        ref {
            button = it
            onDispose { button = null }
        }
        onClick { event ->
            // Otherwise it counts as a click outside of the menu that is already open.
            event.stopPropagation()
            val element = button ?: return@onClick
            if (menu.isOpenFrom(element)) menu.close() else menu.openFrom(element, items)
        }
    }) { BiIcon("bi-three-dots-vertical") }
}

/** What the user has watched, on a picture. Screen readers need a text next to it. */
@Composable
internal fun WatchedOverlay(
    state: UserMediaState?,
    progress: Float? = state?.progress,
    status: String? = "Watched",
) {
    val unwatched = state?.unwatchedCount ?: 0
    when {
        progress != null -> {
            Div({
                classes("as-poster-progress")
                attr("aria-hidden", "true")
            }) {
                Div({ style { width((progress * 100).percent) } })
            }
        }

        state?.isWatched == true -> {
            Div({
                classes("as-poster-badge", "watched")
                status?.let { attr("title", it) }
                attr("aria-hidden", "true")
            }) { BiIcon("bi-check-lg") }
        }

        unwatched > 0 -> {
            Div({
                classes("as-poster-badge")
                attr("title", "$unwatched unwatched")
                attr("aria-hidden", "true")
            }) { Text(if (unwatched > 99) "99+" else unwatched.toString()) }
        }
    }
}

/** Of something that can be continued. */
internal val MediaCardModel.wideImages: List<CardImage>
    get() = showId.let { showId ->
        if (showId == null) {
            listOf(CardImage(metadataId, ImageType.BACKDROP), CardImage(metadataId))
        } else {
            listOf(CardImage(metadataId), CardImage(showId, ImageType.BACKDROP), CardImage(showId))
        }
    }

/** Null for an unknown runtime. */
internal val MediaCardModel.timeLeft: String?
    get() = remaining?.let { if (it < 1.minutes) "Less than a minute left" else "${it.asFriendlyString()} left" }

@Composable
internal fun PosterImage(
    images: List<CardImage>,
    title: String,
    width: Int,
    icon: String = "bi-film",
) {
    val client = LocalAnyStreamClient.current
    val versions = LocalMediaImageVersions.current
    val urls = images.map { (id, type) ->
        val version = versions.version(id, type)
        client.images.buildImageUrl(type.name.lowercase(), id, width) + if (version > 0L) "&t=$version" else ""
    }
    var failed by remember(urls) { mutableStateOf(0) }
    val url = urls.getOrNull(failed)
    if (url == null) {
        Div({
            classes("as-poster-fallback")
            attr("aria-hidden", "true")
        }) {
            BiIcon(icon)
            Span { Text(title) }
        }
        return
    }
    key(url) {
        var isLoaded by remember { mutableStateOf(false) }
        Img(url) {
            classes("as-poster-image")
            if (isLoaded) classes("loaded")
            attr("loading", "lazy")
            attr("decoding", "async")
            ref { element ->
                element.onload = {
                    isLoaded = true
                    null
                }
                element.onerror = { _, _, _, _, _ ->
                    failed++
                    null
                }
                onDispose {
                    element.onload = null
                    element.onerror = null
                }
            }
        }
    }
}

/** An empty card of the same size. */
@Composable
internal fun PosterCardSkeleton(
    isWide: Boolean = false,
    isSquare: Boolean = false,
) {
    Div({
        classes("as-poster-card")
        if (isWide) classes("as-poster-wide")
        if (isSquare) classes("as-poster-square")
        attr("aria-hidden", "true")
    }) {
        Div({ classes("as-poster", "as-shimmer") })
        Div({ classes("as-poster-caption") }) {
            Div({ classes("as-poster-title") }) { Div({ classes("as-poster-skeleton-line", "as-shimmer") }) }
            Div({ classes("as-poster-subtitle") }) { Text("\u00A0") }
        }
    }
}

/**
 * The menu of the card of [id], empty when there is nothing to choose.
 * [watchingId] is the movie or show that can be taken off the list with [listName].
 */
internal fun WatchStates.cardMenu(
    id: MetadataId,
    title: String,
    watchingId: MetadataId? = null,
    listName: String = "",
    onOpenShow: (() -> Unit)? = null,
): List<ContextMenuItem> =
    buildList {
        val state = get(id)
        if (state != null) {
            if (!state.isWatched) {
                add(ContextMenuItem.action("Mark as watched", icon = "bi-check2-circle") { setWatched(id, title, true) })
            }
            if (state.isWatched || state.unwatchedCount != null) {
                add(ContextMenuItem.action("Mark as unwatched", icon = "bi-circle") { setWatched(id, title, false) })
            }
            if (watchingId != null) {
                add(
                    ContextMenuItem.action("Remove from $listName", icon = "bi-x-circle") {
                        removeFromWatching(watchingId, title)
                    },
                )
            }
        }
        if (onOpenShow != null) add(ContextMenuItem.action("Go to show", icon = "bi-tv", onClick = onOpenShow))
    }
