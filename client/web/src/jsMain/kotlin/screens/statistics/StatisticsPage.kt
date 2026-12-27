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
package anystream.screens.statistics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import anystream.LocalAnyStreamClient
import anystream.components.Avatar
import anystream.components.EmptyAction
import anystream.components.EmptyState
import anystream.components.ErrorBar
import anystream.components.ErrorState
import anystream.components.LocalMobileNavigation
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.components.activity.BiIcon
import anystream.models.MediaKind
import anystream.models.UserPublic
import anystream.presentation.core.LastLoaded
import anystream.presentation.statistics.StatsAction
import anystream.presentation.statistics.StatsContent
import anystream.presentation.statistics.StatsPageModel
import anystream.presentation.statistics.StatsPlace
import anystream.presentation.statistics.StatsPresenter
import anystream.presentation.statistics.StatsProps
import anystream.presentation.statistics.StatsTab
import anystream.presentation.statistics.StatsText
import anystream.presentation.statistics.label
import anystream.presentation.statistics.reviewTitle
import anystream.presentation.statistics.subtitle
import anystream.screens.settings.sections.browserZoneId
import app.softwork.routingcompose.Router
import io.ktor.http.formUrlEncode
import io.ktor.http.parseQueryString
import kotlinx.browser.document
import kotlinx.browser.window
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.Element
import org.w3c.dom.HTMLElement
import org.w3c.dom.asList

private const val NARROW_WIDTH = 768
private const val PANEL_ID = "stats-panel"

/** The first card, with how much it was and when. */
private const val TIME_CARD = "time"

/**
 * What was played, by the user or by everyone on the server. What is chosen is in the address.
 *
 * @param isServer only for those who may see what others play.
 */
@Composable
internal fun StatisticsPage(isServer: Boolean) {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    val toaster = LocalToaster.current
    val navigation = LocalMobileNavigation.current
    val isNarrow = navigation?.mobile ?: remember { window.innerWidth < NARROW_WIDTH }
    val presenter = remember(client) { StatsPresenter(client) }
    val lastLoaded = remember { LastLoaded() }
    val address by router.getPath("/")
    val path = remember { address.substringBefore('?') }
    val model = presenter.model(
        StatsProps(
            isServer = isServer,
            initial = placeOf(address, path),
            zoneId = remember { browserZoneId() },
            lastLoaded = lastLoaded,
            onPlaceChanged = { place, replaces ->
                val query = place.toParameters().toList().formUrlEncode()
                router.navigate(if (query.isEmpty()) path else "$path?$query", replace = replaces)
            },
            onOpenTitle = { router.navigate("/media/${it.value}") },
        ),
    )
    LaunchedEffect(isNarrow) { model.onAction(StatsAction.SetNarrow(isNarrow)) }
    LaunchedEffect(model.message) {
        val message = model.message ?: return@LaunchedEffect
        toaster.show(message, ToastLevel.Warning)
        model.onAction(StatsAction.MessageShown)
    }
    // Numbers of another time would be wrong below the filters.
    val content = model.content?.takeIf { !model.hasFailed || it.place == model.place }
    val shownPlace = content?.place ?: model.place
    val tips = remember { ChartTips() }
    val focus = remember { StatisticsFocus() }
    Div({
        classes(STATISTICS_PAGE)
        ref { element ->
            focus.page = element
            onDispose { focus.page = null }
        }
        addEventListener("pointerdown") { tips.onPointerDown(it.nativeEvent) }
        onKeyDown { tips.onKeyDown() }
        onClick { event -> focus.onPress(event.target as? Element, shownPlace) }
    }) {
        CompositionLocalProvider(LocalChartTips provides tips) {
            when {
                model.isServerOutdated -> {
                    StatisticsHeader(model, StatsPlace())
                    EmptyState("bi-bar-chart", StatsText.SERVER_OUTDATED)
                }

                model.isEmpty -> {
                    StatisticsHeader(model, StatsPlace())
                    NoHistory(isServer)
                }

                else -> {
                    LoadedStatistics(model, content, shownPlace, isNarrow)
                }
            }
            ChartTipBox(tips)
        }
        model.play?.let { play -> key(play.id) { PlayDialog(play, model) } }
    }
    DisposableEffect(content) {
        tips.hide()
        if (content != null) focus.onShown(content.place)
        onDispose { }
    }
}

/** Stays the same while another page than that of [path] is opened. */
@Composable
private fun placeOf(
    address: String,
    path: String,
): StatsPlace {
    val last = remember { arrayOf(address) }
    if (address.substringBefore('?') == path) last[0] = address
    val query = last[0].substringAfter('?', "")
    return remember(query) {
        val parameters = parseQueryString(query)
        StatsPlace.parse(parameters.names().associateWith { parameters[it].orEmpty() })
    }
}

@Composable
private fun NoHistory(isServer: Boolean) {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    val libraries by client.library.libraries.collectAsState()
    val movies = libraries.firstOrNull { it.mediaKind == MediaKind.MOVIE }
    EmptyState(
        icon = "bi-bar-chart",
        title = StatsText.NO_HISTORY,
        body = if (isServer) StatsText.NO_SERVER_HISTORY else StatsText.NO_OWN_HISTORY,
        action = EmptyAction("Browse movies") { router.navigate(movies?.let { "/library/${it.id.value}" } ?: "/home") },
    )
}

@Composable
private fun LoadedStatistics(
    model: StatsPageModel,
    content: StatsContent?,
    place: StatsPlace,
    isNarrow: Boolean,
) {
    val hasTabs = place.titleId == null && place.reviewYear == null
    if (content is StatsContent.Title) {
        BackButton(StatsText.STATISTICS) { model.onAction(StatsAction.SelectTab(place.tab)) }
        StatsTitleHeader(content.title, model.person?.takeIf { it.id == place.filter.userId })
    } else {
        StatisticsHeader(model, place, content)
    }
    if (model.options != null) {
        if (place.reviewYear == null) StatsFilterRow(model, isNarrow)
        if (hasTabs) StatisticsTabs(model)
        if (place.reviewYear == null) {
            StatsFilterChips(model)
            StatsPath(model)
        }
    }
    if (content == null) {
        if (model.hasFailed) ErrorState(StatsText.LOADING_FAILED) { model.onAction(StatsAction.Retry) } else StatisticsSkeleton()
        return
    }
    if (model.hasFailed) ErrorBar(StatsText.LOADING_FAILED) { model.onAction(StatsAction.Retry) }
    Div({
        classes("as-stats-panel")
        if (model.isLoading) {
            classes("is-loading")
            attr("aria-busy", "true")
        }
        if (hasTabs) {
            id(PANEL_ID)
            attr("role", "tabpanel")
            attr("aria-label", place.tab.label)
        }
    }) {
        key(content::class) {
            when (content) {
                is StatsContent.Overview -> StatsOverviewPage(model, content, isNarrow)
                is StatsContent.People -> StatsPeoplePage(model, content)
                is StatsContent.Titles -> StatsTitlesPage(model, content)
                is StatsContent.Playback -> StatsPlaybackPage(model, content, isNarrow)
                is StatsContent.Library -> StatsLibraryPage(model, content)
                is StatsContent.History -> StatsHistoryPage(model, content)
                is StatsContent.Title -> StatsTitlePage(model, content, isNarrow)
                is StatsContent.Review -> YearInReview(model, content)
            }
        }
    }
}

@Composable
private fun BackButton(
    label: String,
    onClick: () -> Unit,
) {
    Button({
        classes("as-stats-link", "as-stats-back")
        type(ButtonType.Button)
        attr("aria-label", "Back to ${label.lowercase()}")
        onClick { onClick() }
    }) {
        BiIcon("bi-chevron-left")
        Text(label)
    }
}

@Composable
private fun StatisticsHeader(
    model: StatsPageModel,
    place: StatsPlace,
    content: StatsContent? = null,
) {
    val person = model.person?.takeIf { it.id == place.filter.userId }
    val reviewYear = place.reviewYear
    when {
        reviewYear != null || place.titleId != null -> BackButton(StatsText.STATISTICS) { model.onAction(StatsAction.SelectTab(place.tab)) }
        person != null -> BackButton(StatsText.EVERYONE) { model.onAction(StatsAction.OpenUser(null)) }
    }
    Div({ classes("as-settings-intro", "as-stats-header") }) {
        if (person != null) Avatar(person.displayName, 40, person.avatarColor)
        Div({ classes("as-setting-text") }) {
            H2 { Text(if (reviewYear != null) reviewTitle(reviewYear) else person?.displayName ?: StatsText.STATISTICS) }
            P({ classes("as-setting-hint") }) {
                Text(
                    when {
                        content is StatsContent.Review -> content.review.subtitle(model.today)
                        !model.isServer -> StatsText.OWN
                        person != null -> StatsText.PERSON
                        else -> StatsText.SERVER
                    },
                )
            }
        }
        val years = model.options?.years.orEmpty()
        when {
            reviewYear != null -> if (years.size > 1) {
                StatsSelect("Year", years.map { it to "$it" }, reviewYear, isLimited = false) { model.onAction(StatsAction.OpenReview(it)) }
            }

            model.isServer -> PersonSelect(model)

            place.titleId == null -> model.reviewYear?.let { ReviewButton(it, model) }
        }
    }
}

@Composable
private fun ReviewButton(
    year: Int,
    model: StatsPageModel,
) {
    Button({
        classes("as-btn-secondary")
        type(ButtonType.Button)
        attr(KEY, "review")
        onClick { model.onAction(StatsAction.OpenReview(year)) }
    }) {
        BiIcon("bi-stars")
        Text(reviewTitle(year))
    }
}

@Composable
private fun PersonSelect(model: StatsPageModel) {
    val users = model.options?.users.orEmpty()
    if (users.size < 2 && model.person == null) return
    val choices = remember(users) { listOf<Pair<UserPublic?, String>>(null to StatsText.EVERYONE) + users.map { it to it.displayName } }
    val selected = users.firstOrNull { it.id == model.filter.userId }
    StatsSelect("User", choices, selected, selected != null) { model.onAction(StatsAction.OpenUser(it)) }
}

@Composable
private fun StatisticsTabs(model: StatsPageModel) {
    Div({
        classes("as-stats-tabs")
        attr("role", "tablist")
        attr("aria-label", StatsText.STATISTICS)
        onKeyDown { event ->
            val tabs = model.tabs
            val index = tabs.indexOf(model.tab)
            val next = when (event.key) {
                "ArrowLeft" -> (index + tabs.size - 1) % tabs.size
                "ArrowRight" -> (index + 1) % tabs.size
                "Home" -> 0
                "End" -> tabs.lastIndex
                else -> return@onKeyDown
            }
            event.preventDefault()
            ((event.currentTarget as Element).children.item(next) as? HTMLElement)?.focus()
            model.onAction(StatsAction.SelectTab(tabs[next]))
        }
    }) { model.tabs.forEach { tab -> key(tab) { StatisticsTab(tab, model) } } }
}

@Composable
private fun StatisticsTab(
    tab: StatsTab,
    model: StatsPageModel,
) {
    val isSelected = tab == model.tab
    Button({
        type(ButtonType.Button)
        attr("role", "tab")
        attr("aria-selected", "$isSelected")
        attr("aria-controls", PANEL_ID)
        tabIndex(if (isSelected) 0 else -1)
        onClick { model.onAction(StatsAction.SelectTab(tab)) }
    }) { Text(tab.label) }
}

@Composable
private fun StatisticsSkeleton() {
    Div({
        classes("as-stats-skeleton")
        attr("role", "status")
        attr("aria-label", "Loading")
    }) {
        Div({ classes("as-shimmer") })
        Div({ classes("as-shimmer") })
        Div({ classes("as-shimmer") })
    }
}

/**
 * Pressing a part of a chart replaces it with what is behind it, so the focus would be gone. It moves to the heading of
 * the same card, and on the way back to what was pressed.
 */
private class StatisticsFocus {
    var page: HTMLElement? = null
    private val pressedKeys = mutableMapOf<StatsPlace, String>()
    private var pressedKey: String? = null
    private var pressedCard: String? = null
    private var pressed: Element? = null
    private var taken: Element? = null
    private var shown: StatsPlace? = null

    fun onPress(
        target: Element?,
        place: StatsPlace,
    ) {
        if (target == null || target.closest("dialog") != null) return
        pressed = target.closest("button, a, select") ?: target
        pressedKey = target.closest("[$KEY]")?.getAttribute(KEY)
        pressedCard = target.closest("[$CARD]")?.getAttribute(CARD)
        pressedKey?.let { pressedKeys[place] = it }
    }

    fun onShown(place: StatsPlace) {
        val before = shown
        shown = place
        val page = page ?: return
        val pressed = pressed
        if (before == null || pressed == null) return
        val isSamePage = before.subject == place.subject
        val focused = document.activeElement
        // Some browsers never focus a button that is pressed with the mouse.
        val isLost = focused === taken || (!pressed.isConnected && (focused == null || focused === document.body))
        if (before == place) {
            // An entry was removed. Otherwise only more were loaded.
            if (isLost && pressedKey != null) page.find(CARD, pressedCard)?.querySelector("h3")?.takeFocus()
            return
        }
        val former = page.find(KEY, pressedKeys[place])
        // Another time that was opened further down, for example in the calendar.
        val isOpenedBelow =
            former == null && before.filter.range != place.filter.range && pressedCard != null && pressedCard != TIME_CARD
        if (former == null && (!isSamePage || isOpenedBelow)) page.closest(".as-settings-page")?.scrollTop = 0.0
        if (!isLost && !(isOpenedBelow && focused === pressed)) return
        if (former != null) {
            (former as HTMLElement).focus()
        } else {
            val shownCard = if (isOpenedBelow) TIME_CARD else pressedCard
            val card = if (isSamePage) page.find(CARD, shownCard)?.querySelector("h3") else null
            (card ?: page.querySelector("h2"))?.takeFocus()
        }
    }

    /** What the page is about. */
    private val StatsPlace.subject: List<Any?> get() = listOf(titleId, reviewYear, filter.userId)

    /** Titles can be in the attribute, which a selector would have to escape. */
    private fun Element.find(
        attribute: String,
        value: String?,
    ): Element? {
        if (value == null) return null
        return querySelectorAll("[$attribute]").asList().map { it as Element }.firstOrNull { it.getAttribute(attribute) == value }
    }

    private fun Element.takeFocus() {
        val heading = this as HTMLElement
        heading.tabIndex = -1
        heading.focus()
        taken = heading
    }
}
