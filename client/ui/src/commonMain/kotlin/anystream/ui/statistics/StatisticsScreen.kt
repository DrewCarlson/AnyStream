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
package anystream.ui.statistics

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.EventBusy
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import anystream.presentation.statistics.StatsAction
import anystream.presentation.statistics.StatsContent
import anystream.presentation.statistics.StatsPageModel
import anystream.presentation.statistics.StatsPaging
import anystream.presentation.statistics.StatsPlace
import anystream.presentation.statistics.StatsText
import anystream.presentation.statistics.reviewTitle
import anystream.presentation.statistics.subtitle
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.MessageBar
import anystream.ui.components.RoundIconButton
import anystream.ui.components.ScreenHeader
import anystream.ui.components.Skeleton
import anystream.ui.components.SkeletonBox
import anystream.ui.components.StatusScreen
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.BackHandler
import anystream.ui.util.WindowSize
import anystream.ui.util.bottomInset
import anystream.ui.util.fadesAtEnds
import anystream.ui.util.focusShape
import anystream.ui.util.hasSideTabs
import anystream.ui.util.keepsFocus
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.scrollsToEnds
import anystream.ui.util.windowSize

/** What the parts of the page need to know about its size, outside of what is composed. */
internal class StatsLayout(
    val posterColumns: Int,
)

@Composable
private fun statsLayout(): StatsLayout =
    StatsLayout(
        posterColumns = when (windowSize) {
            WindowSize.COMPACT -> if (hasSideTabs) 5 else 3
            WindowSize.MEDIUM -> 4
            WindowSize.TELEVISION -> 7
            WindowSize.EXPANDED -> 5
            WindowSize.LARGE -> 6
        },
    )

/** Two places with the same one keep where the user was on the page. */
private val StatsPlace.page: String
    get() = listOf(reviewYear, titleId?.value, filter.userId?.value, tab).joinToString()

/** The page with its time. */
private val StatsPlace.view: String get() = "$page, ${filter.range}"

/** What was played, by the user or by everyone on the server. Every part of it leads to what is behind it. */
@Composable
internal fun StatsScreen(
    model: StatsPageModel,
    onBackClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val isNarrow = windowSize == WindowSize.COMPACT
    LaunchedEffect(isNarrow) { model.onAction(StatsAction.SetNarrow(isNarrow)) }
    BackHandler(enabled = model.canGoBack) { model.onAction(StatsAction.Back) }
    val layout = statsLayout()
    val state = rememberLazyListState()
    KeepPagePlaces(state, model)
    Box(modifier.fillMaxSize()) {
        LazyColumn(
            state = state,
            modifier = Modifier.fillMaxSize().fadesAtEnds(state).scrollsToEnds(state),
            contentPadding = PaddingValues(bottom = Space.l + navigationBarHeight()),
            verticalArrangement = Arrangement.spacedBy(Space.s),
        ) {
            item(key = "header") {
                StatsHeader(model, if (model.canGoBack) ({ model.onAction(StatsAction.Back) }) else onBackClick)
            }
            pageItems(model, layout)
        }
        MessageBar(model.message, { model.onAction(StatsAction.MessageShown) }, Modifier.align(Alignment.BottomCenter).bottomInset())
    }
    model.play?.let { PlayDialog(it, model) }
}

/**
 * Another page starts at its top, and going back leads to where the user was. The tabs stay, so they keep the focus. Another
 * time does the same when it was opened further down, for example in the calendar.
 */
@Composable
private fun KeepPagePlaces(
    state: LazyListState,
    model: StatsPageModel,
) {
    val page = model.place.page
    val view = model.place.view
    var shownPage by rememberSaveable { mutableStateOf(page) }
    var shownView by rememberSaveable { mutableStateOf(view) }
    var places by rememberSaveable { mutableStateOf(emptyMap<String, List<Int>>()) }
    // Before anything of the other time is laid out.
    val isAtTop = remember(state) {
        derivedStateOf { state.layoutInfo.visibleItemsInfo.any { it.key == "filters" || it.key == "time" } }
    }.value
    LaunchedEffect(view) {
        if (shownView == view) return@LaunchedEffect
        val isKept = shownPage == page && isAtTop && view !in places
        // On the way back from another time it isn't needed anymore.
        val isLeft = shownPage == page && view in places
        if (!isKept && !isLeft) places = places + (shownView to listOf(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset))
        shownPage = page
        shownView = view
        if (!isKept) state.scrollToItem(0)
    }
    val isLoaded = model.content?.place?.view == view
    LaunchedEffect(view, isLoaded) {
        val (index, offset) = places[view]?.takeIf { isLoaded } ?: return@LaunchedEffect
        places = places - view
        state.scrollToItem(index, offset)
    }
}

private fun LazyListScope.pageItems(
    model: StatsPageModel,
    layout: StatsLayout,
) {
    // What belongs to another page would only be confusing.
    val content = model.content?.takeIf { it.place.page == model.place.page }
    val onRetry = { model.onAction(StatsAction.Retry) }
    when {
        model.isServerOutdated -> {
            item(key = "outdated") { ErrorState(StatsText.SERVER_OUTDATED, onRetry) }
            return
        }

        model.options == null -> {
            item(key = "loading") { if (model.hasFailed) ErrorState(StatsText.LOADING_FAILED, onRetry) else LoadingCards() }
            return
        }

        model.isEmpty -> {
            item(key = "empty") {
                val text = if (model.isServer) StatsText.NO_SERVER_HISTORY else StatsText.NO_OWN_HISTORY
                EmptyState("${StatsText.NO_HISTORY}. $text", Icons.Rounded.BarChart)
            }
            return
        }
    }
    if (content is StatsContent.Title) card(model, "title") { TitleHeader(content.title, model) }
    if (model.place.reviewYear == null) {
        item(key = "filters") { FilterRow(model, Modifier.pageWidth()) }
        if (model.place.titleId == null) item(key = "tabs") { Tabs(model, Modifier.pageWidth()) }
        item(key = "path") { PathAndChips(model, Modifier.pageWidth()) }
    }
    if (content == null) {
        item(key = "content") { if (model.hasFailed) ErrorState(StatsText.LOADING_FAILED, onRetry) else StatusScreen() }
        return
    }
    if (model.hasFailed) item(key = "failed") { FailedRow(onRetry, Modifier.pageWidth()) }
    when (content) {
        is StatsContent.Overview -> overviewItems(model, content)
        is StatsContent.People -> peopleItems(model, content)
        is StatsContent.Titles -> titlesItems(model, content, layout)
        is StatsContent.Playback -> playbackItems(model, content)
        is StatsContent.Library -> libraryItems(model, content)
        is StatsContent.History -> historyItems(model, content)
        is StatsContent.Title -> titleItems(model, content)
        is StatsContent.Review -> reviewItems(model, content)
    }
}

/** Whether what is shown doesn't belong to the filters, because the next one is loaded or couldn't be. */
internal val StatsPageModel.showsFormerContent: Boolean
    get() = (isLoading || hasFailed) && content?.place != place

/** Something that was loaded, it fades when it [showsFormerContent]. */
internal fun LazyListScope.card(
    model: StatsPageModel,
    key: Any,
    contentType: Any? = null,
    content: @Composable LazyItemScope.() -> Unit,
) = item(key = key, contentType = contentType) {
    Box(Modifier.pageWidth().then(if (model.showsFormerContent) Modifier.alpha(0.6f) else Modifier)) { content() }
}

/** The end of a list with more pages. */
internal fun LazyListScope.moreItem(
    model: StatsPageModel,
    paging: StatsPaging,
) {
    if (!paging.hasMore) return
    card(model, "more") {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            if (paging.hasFailed) Hint(StatsText.LOADING_FAILED)
            TextButton(
                onClick = { model.onAction(StatsAction.LoadMore) },
                modifier = Modifier.keepsFocus().heightIn(min = 48.dp),
            ) { Text(if (paging.isLoading) "Loading…" else StatsText.SHOW_MORE) }
        }
    }
}

/** When the filters leave nothing. */
internal fun LazyListScope.nothingItem(model: StatsPageModel) =
    item(key = "nothing") {
        if (!model.hasFilters) {
            EmptyState("${StatsText.NO_HISTORY}.", Icons.Rounded.BarChart)
            return@item
        }
        EmptyState(
            message = "${StatsText.NOTHING_FITS}. ${StatsText.TRY_FEWER_FILTERS}",
            icon = Icons.Rounded.EventBusy,
            actionLabel = StatsText.RESET_FILTERS,
            onAction = { model.onAction(StatsAction.ResetFilters) },
        )
    }

@Composable
private fun StatsHeader(
    model: StatsPageModel,
    onBackClick: (() -> Unit)?,
) {
    val reviewYear = model.place.reviewYear
    val person = model.person
    val content = model.content
    Column {
        ScreenHeader(
            title = when {
                reviewYear != null -> reviewTitle(reviewYear)
                person != null -> person.displayName
                else -> StatsText.STATISTICS
            },
            onBackClick = onBackClick,
            modifier = Modifier.pageWidth(hasMargins = false),
            margin = Space.m,
            endMargin = Space.m,
        ) {
            // They have a visible edge, which has to be at the margin.
            Box(Modifier.padding(end = Space.s)) {
                when {
                    reviewYear != null -> ReviewYears(model, reviewYear)
                    model.isServer && model.place.titleId == null -> PersonChoice(model)
                    model.place.titleId == null -> ReviewButton(model)
                }
            }
        }
        Text(
            text = when {
                reviewYear != null && content is StatsContent.Review -> content.review.subtitle(model.today)
                !model.isServer -> StatsText.OWN
                person != null -> StatsText.PERSON
                else -> StatsText.SERVER
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.pageWidth(),
        )
    }
}

@Composable
private fun ReviewButton(model: StatsPageModel) {
    val year = model.reviewYear ?: return
    val onClick = { model.onAction(StatsAction.OpenReview(year)) }
    if (windowSize == WindowSize.COMPACT) {
        RoundIconButton(Icons.Rounded.AutoAwesome, reviewTitle(year), onClick)
    } else {
        FilterButton(reviewTitle(year), Icons.Rounded.AutoAwesome, onClick, description = reviewTitle(year), hasMenu = false)
    }
}

@Composable
private fun ReviewYears(
    model: StatsPageModel,
    year: Int,
) {
    val years = model.options?.years.orEmpty()
    if (years.size < 2) return
    MenuButton(
        label = "$year",
        description = "Year: $year",
        isSelected = false,
        groups = listOf(
            MenuGroup(years.map { MenuAction("$it", isSelected = it == year) { model.onAction(StatsAction.OpenReview(it)) } }),
        ),
    )
}

@Composable
private fun PersonChoice(model: StatsPageModel) {
    val users = model.options?.users.orEmpty()
    if (users.size < 2) return
    val label = model.person?.displayName ?: StatsText.EVERYONE
    val everyone = MenuAction(StatsText.EVERYONE, isSelected = model.person == null) { model.onAction(StatsAction.OpenUser(null)) }
    val people = users.map { user ->
        MenuAction(user.displayName, isSelected = user.id == model.person?.id) { model.onAction(StatsAction.OpenUser(user)) }
    }
    MenuButton(label, description = "Person: $label", isSelected = false, groups = listOf(MenuGroup(listOf(everyone) + people)))
}

@Composable
private fun Tabs(
    model: StatsPageModel,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Row(modifier.horizontalScroll(rememberScrollState()).selectableGroup()) {
        model.tabs.forEach { tab ->
            val isSelected = tab == model.tab
            Column(
                modifier = Modifier
                    .keepsFocus()
                    .focusShape(Corners.small)
                    .selectable(isSelected, role = Role.Tab) { model.onAction(StatsAction.SelectTab(tab)) }
                    .heightIn(min = 48.dp)
                    .padding(horizontal = Space.s),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = tab.label,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (isSelected) scheme.onSurface else scheme.onSurfaceVariant,
                )
                Box(
                    Modifier
                        .padding(top = Space.xxs)
                        .widthIn(min = Space.l)
                        .height(2.dp)
                        .background(if (isSelected) colors.primary else Color.Transparent, Corners.full),
                )
            }
        }
    }
}

/** What is already there stays when something newer can't be loaded. */
@Composable
private fun FailedRow(
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = StatsText.LOADING_FAILED,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
        )
        TextButton(onClick = onRetry, modifier = Modifier.keepsFocus().heightIn(min = 48.dp)) { Text(StatsText.TRY_AGAIN) }
    }
}

@Composable
private fun LoadingCards() {
    Skeleton(Modifier.pageWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
            SkeletonBox(Modifier.widthIn(max = 220.dp).fillMaxWidth().height(48.dp), Corners.full)
            SkeletonBox(Modifier.fillMaxWidth().height(320.dp), Corners.medium)
            CardRow(
                first = { SkeletonBox(it.fillMaxWidth().height(220.dp), Corners.medium) },
                second = { SkeletonBox(it.fillMaxWidth().height(220.dp), Corners.medium) },
            )
        }
    }
}
