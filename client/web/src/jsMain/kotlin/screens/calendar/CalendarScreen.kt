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
package anystream.screens.calendar

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.CALENDAR_ADDRESS
import anystream.components.CardImage
import anystream.components.Chips
import anystream.components.ChoiceChip
import anystream.components.ContextMenuItem
import anystream.components.Dialog
import anystream.components.FilterButton
import anystream.components.FilterPanel
import anystream.components.IconButton
import anystream.components.MediaShelf
import anystream.components.OverflowMenu
import anystream.components.PAGE_CONTENT
import anystream.components.PageHeader
import anystream.components.PosterCard
import anystream.components.RemovableChip
import anystream.components.SegmentedControl
import anystream.components.rememberContextMenuState
import anystream.models.ImageType
import anystream.models.api.CalendarKind
import anystream.models.api.CalendarScope
import anystream.models.api.NewEpisode
import anystream.presentation.calendar.CalendarScreenModel
import anystream.presentation.calendar.CalendarView
import anystream.presentation.newepisodes.details
import anystream.screens.CalendarFeedControls
import anystream.screens.FollowedShowsDialog
import anystream.screens.NewEpisodesList
import anystream.screens.rememberCalendarFeed
import app.softwork.routingcompose.Router
import io.ktor.http.parseQueryString
import kotlinx.browser.document
import kotlinx.browser.window
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.Element
import org.w3c.dom.events.Event
import web.resize.ResizeObserver

/** From these widths of the page on, seven columns have room for titles, and for posters next to them. */
private const val MEDIUM_PAGE = 768
private const val WIDE_PAGE = 980

/** Windows of this height have room for one more title a day. */
private const val TALL_WINDOW = 1050

internal enum class CalendarSize {
    /** A strip or grid of days, with the titles of the chosen one below it. */
    NARROW,

    /** Seven columns with titles. */
    MEDIUM,

    /** Seven columns with titles and posters. */
    WIDE,
}

/** What comes out when, together with the episodes that have arrived. */
@Composable
internal fun CalendarScreen(model: CalendarScreenModel) {
    var width by remember { mutableStateOf(document.getElementById(PAGE_CONTENT)?.clientWidth ?: window.innerWidth) }
    val size = when {
        width < MEDIUM_PAGE -> CalendarSize.NARROW
        width < WIDE_PAGE -> CalendarSize.MEDIUM
        else -> CalendarSize.WIDE
    }
    val router = Router.current
    val address by router.getPath("/")
    // Only links have a view in the address. It doesn't change what the page opens with the next time.
    val linkedView = viewIn(address)
    val view = when {
        !model.isSupported -> CalendarView.NEW_EPISODES
        else -> linkedView ?: model.view ?: if (size == CalendarSize.NARROW) CalendarView.AGENDA else CalendarView.MONTH
    }
    var isChoosingShows by remember { mutableStateOf(false) }
    val feed = rememberCalendarFeed()
    var isSubscribing by remember { mutableStateOf(false) }

    Div({
        classes("as-list-page", "as-calendar-page")
        ref { element ->
            val observer = ResizeObserver { _, _ -> if (element.clientWidth > 0) width = element.clientWidth }
            observer.observe(element.unsafeCast<web.dom.Element>())
            onDispose { observer.disconnect() }
        }
    }) {
        PageHeader(
            title = if (model.isSupported) "Calendar" else CalendarView.NEW_EPISODES.label,
            actions = {
                if (model.isSupported) {
                    SegmentedControl("View", CalendarView.entries.map { it to it.label }, view) {
                        model.onSetView(it)
                        if (linkedView != null) router.navigate(CALENDAR_ADDRESS, replace = true)
                    }
                    if (view != CalendarView.NEW_EPISODES) CalendarFilter(model)
                }
                OverflowMenu(
                    listOf(
                        listOfNotNull(
                            ContextMenuItem.action("Followed shows", "bi-bell") { isChoosingShows = true },
                            ContextMenuItem.action("Calendar link", "bi-link-45deg") { isSubscribing = true }.takeIf { feed.isAvailable },
                        ),
                    ),
                )
            },
        )
        if (view == CalendarView.NEW_EPISODES) {
            Div({ classes("as-list-body") }) { NewEpisodesList(model.newEpisodes, model.today) }
        } else {
            NewEpisodesShelf(model.newEpisodes.episodes.orEmpty())
            Div({ classes("as-list-body") }) {
                ActiveCalendarFilters(model)
                when (view) {
                    CalendarView.MONTH -> CalendarMonthView(model, size, titlesPerDay(size))
                    CalendarView.WEEK -> CalendarWeekView(model, size)
                    else -> CalendarAgendaView(model)
                }
            }
        }
    }
    if (isChoosingShows) FollowedShowsDialog(model.newEpisodes, onClose = { isChoosingShows = false })
    if (isSubscribing) Dialog("Calendar link", onClose = { isSubscribing = false }) { CalendarFeedControls(feed) }
}

internal val CalendarView.addressName: String get() = name.lowercase().replace('_', '-')

private fun viewIn(address: String): CalendarView? {
    val name = parseQueryString(address.substringAfter('?', ""))["view"] ?: return null
    return CalendarView.entries.firstOrNull { it.addressName == name }
}

@Composable
private fun titlesPerDay(size: CalendarSize): Int {
    var isTall by remember { mutableStateOf(window.innerHeight >= TALL_WINDOW) }
    DisposableEffect(Unit) {
        val resize: (Event) -> Unit = { isTall = window.innerHeight >= TALL_WINDOW }
        window.addEventListener("resize", resize)
        onDispose { window.removeEventListener("resize", resize) }
    }
    return (if (size == CalendarSize.WIDE) 2 else 3) + if (isTall) 1 else 0
}

/** What has arrived since the user was here last. */
@Composable
private fun NewEpisodesShelf(episodes: List<NewEpisode>) {
    val menu = rememberContextMenuState()
    MediaShelf(
        title = CalendarView.NEW_EPISODES.label,
        items = episodes.filter { it.isNew },
        key = { it.metadataId },
        url = "$CALENDAR_ADDRESS?view=${CalendarView.NEW_EPISODES.addressName}",
    ) { episode ->
        PosterCard(
            title = episode.showTitle,
            url = "/media/${episode.metadataId}",
            images = listOf(CardImage(episode.metadataId), CardImage(episode.showId, ImageType.BACKDROP), CardImage(episode.showId)),
            menu = menu,
            subtitle = episode.details,
            isWide = true,
            icon = "bi-tv",
        )
    }
}

private val CalendarScope.label: String
    get() = when (this) {
        CalendarScope.ALL -> "Everything"
        CalendarScope.MINE -> "Mine"
    }

private val CalendarKind.label: String
    get() = when (this) {
        CalendarKind.MOVIE -> "Movies"
        CalendarKind.EPISODE -> "Shows"
    }

private val ALL_KINDS = CalendarKind.entries.toSet()

/** The only one that is shown, null for all of them. */
private val CalendarScreenModel.kind: CalendarKind? get() = kinds.singleOrNull()

private fun CalendarScreenModel.clearFilters() {
    onSetScope(CalendarScope.ALL)
    onSetKinds(ALL_KINDS)
}

@Composable
private fun CalendarFilter(model: CalendarScreenModel) {
    FilterButton(count = listOf(model.scope != CalendarScope.ALL, model.kind != null).count { it }) { onClose ->
        FilterPanel(canClear = model.isFiltered, onClear = model::clearFilters, onClose = onClose) {
            H3 { Text("Titles") }
            Chips("Titles") {
                CalendarScope.entries.forEach { scope ->
                    ChoiceChip(scope.label, model.scope == scope) { model.onSetScope(scope) }
                }
            }
            P({ classes("as-calendar-hint") }) { Text("Mine: shows you follow, your watchlist, and your requests") }
            H3 { Text("Type") }
            Chips("Type") {
                ChoiceChip("All", model.kind == null) { model.onSetKinds(ALL_KINDS) }
                CalendarKind.entries.forEach { kind ->
                    ChoiceChip(kind.label, model.kind == kind) { model.onSetKinds(setOf(kind)) }
                }
            }
        }
    }
}

@Composable
private fun ActiveCalendarFilters(model: CalendarScreenModel) {
    if (!model.isFiltered) return
    Div({ classes("as-calendar-filters") }) {
        Chips("Active filters") {
            if (model.scope != CalendarScope.ALL) RemovableChip(model.scope.label) { model.onSetScope(CalendarScope.ALL) }
            model.kind?.let { RemovableChip(it.label) { model.onSetKinds(ALL_KINDS) } }
        }
    }
}

/** Which month or week is open. [notice] says why it is empty. */
@Composable
internal fun CalendarNavigation(
    title: String,
    unit: String,
    isAtToday: Boolean,
    onMove: (Int) -> Unit,
    onToday: () -> Unit,
    notice: @Composable () -> Unit = {},
) {
    Div({ classes("as-calendar-navigation") }) {
        H2({ attr("aria-live", "polite") }) { Text(title) }
        Div({ classes("as-calendar-buttons") }) {
            IconButton("bi-chevron-left", "Previous $unit") { onMove(-1) }
            IconButton("bi-chevron-right", "Next $unit") { onMove(1) }
            Button({
                classes("as-btn-ghost")
                type(ButtonType.Button)
                if (isAtToday) disabled()
                onClick { onToday() }
            }) { Text("Today") }
        }
        notice()
    }
}

/** Says that a month or week is empty, and leads to the [next] release. */
@Composable
internal fun NothingReleased(
    message: String,
    next: String?,
    onNext: () -> Unit,
) {
    Div({
        classes("as-calendar-nothing")
        attr("role", "status")
    }) {
        Text(message)
        if (next != null) {
            Button({
                classes("as-btn-ghost")
                type(ButtonType.Button)
                onClick { onNext() }
            }) { Text(next) }
        }
    }
}

/** The closest parent that scrolls. */
internal fun Element.scrollParent(): Element? =
    generateSequence(parentElement) { it.parentElement }
        .firstOrNull { window.getComputedStyle(it).overflowY.let { overflow -> overflow == "auto" || overflow == "scroll" } }
