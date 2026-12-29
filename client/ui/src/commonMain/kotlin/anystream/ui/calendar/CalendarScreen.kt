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
package anystream.ui.calendar

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import anystream.models.MetadataId
import anystream.models.api.CalendarKind
import anystream.models.api.CalendarScope
import anystream.presentation.calendar.CalendarScreenModel
import anystream.presentation.calendar.CalendarView
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.OverflowMenu
import anystream.ui.components.ScreenHeader
import anystream.ui.profile.NewEpisodesList
import anystream.ui.profile.NewEpisodesScreen
import anystream.ui.profile.followAction
import anystream.ui.statistics.SegmentChoice
import anystream.ui.theme.Space
import anystream.ui.util.WindowSize
import anystream.ui.util.isShortWindow
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin
import anystream.ui.util.windowSize

/** How a calendar uses the window. */
internal enum class CalendarLayout {
    /** The day is below the days. */
    STACKED,

    /** The day is beside the days, where a window is wide but not high. */
    BESIDE,

    /** The days show their releases by themselves. */
    WIDE,
}

@Composable
private fun monthLayout(): CalendarLayout {
    val size = windowSize
    return when {
        size == WindowSize.COMPACT -> CalendarLayout.STACKED
        size == WindowSize.TELEVISION || isShortWindow -> CalendarLayout.BESIDE
        else -> CalendarLayout.WIDE
    }
}

/** When movies and episodes come out. */
@Composable
internal fun CalendarScreen(
    model: CalendarScreenModel,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!model.isSupported) {
        NewEpisodesScreen(model.newEpisodes, onMediaClick, onBackClick, modifier)
        return
    }
    val size = windowSize
    val view = model.view ?: if (size >= WindowSize.EXPANDED) CalendarView.MONTH else CalendarView.AGENDA
    Column(modifier.fillMaxSize()) {
        CalendarHeader(model, view, onBackClick)
        when (view) {
            CalendarView.NEW_EPISODES -> NewEpisodesList(model.newEpisodes, onMediaClick)

            CalendarView.AGENDA -> AgendaView(model, onMediaClick)

            CalendarView.WEEK -> if (size >=
                WindowSize.TELEVISION
            ) {
                WeekView(model, onMediaClick)
            } else {
                StackedView(model, view, onMediaClick)
            }

            CalendarView.MONTH -> when (monthLayout()) {
                CalendarLayout.STACKED -> StackedView(model, view, onMediaClick)
                CalendarLayout.BESIDE -> BesideView(model, onMediaClick)
                CalendarLayout.WIDE -> WideMonthView(model, onMediaClick)
            }
        }
    }
}

@Composable
private fun CalendarHeader(
    model: CalendarScreenModel,
    view: CalendarView,
    onBackClick: () -> Unit,
) {
    val isNarrow = windowSize == WindowSize.COMPACT
    ScreenHeader(title = "Calendar", onBackClick = onBackClick) {
        if (!isNarrow) ViewChoice(model, view, Modifier.padding(end = Space.xs))
        if (view != CalendarView.NEW_EPISODES) FilterMenu(model)
        OverflowMenu(listOf(MenuGroup(model.newEpisodes.followAction)), isFilled = false)
    }
    if (isNarrow) {
        Box(
            modifier = Modifier.fillMaxWidth().padding(start = screenMargin, end = screenEndMargin, bottom = Space.xs),
            contentAlignment = Alignment.CenterStart,
        ) { ViewChoice(model, view) }
    }
}

@Composable
private fun ViewChoice(
    model: CalendarScreenModel,
    view: CalendarView,
    modifier: Modifier = Modifier,
) = SegmentChoice(
    label = "View",
    options = CalendarView.entries.map { it to it.label },
    selected = view,
    onSelect = model.onSetView,
    modifier = modifier,
    // All of them are in sight on small phones too.
    padding = if (windowSize == WindowSize.COMPACT) Space.s else Space.m,
)

private val CalendarScope.label: String
    get() = when (this) {
        CalendarScope.ALL -> "Everything"
        CalendarScope.MINE -> "Mine"
    }

private val Set<CalendarKind>.label: String
    get() = when (singleOrNull()) {
        CalendarKind.MOVIE -> "Movies"
        CalendarKind.EPISODE -> "Shows"
        null -> "Movies and shows"
    }

@Composable
private fun FilterMenu(model: CalendarScreenModel) {
    val scopes = CalendarScope.entries.map { scope ->
        MenuAction(
            label = scope.label,
            isSelected = scope == model.scope,
            detail = "Shows you follow, your watchlist and requests".takeIf { scope == CalendarScope.MINE },
            onClick = { model.onSetScope(scope) },
        )
    }
    val kinds = (listOf(CalendarKind.entries.toSet()) + CalendarKind.entries.map(::setOf)).map { kinds ->
        MenuAction(kinds.label, isSelected = kinds == model.kinds) { model.onSetKinds(kinds) }
    }
    val active = listOf(model.scope != CalendarScope.ALL, model.kinds.size < CalendarKind.entries.size).count { it }
    OverflowMenu(
        groups = listOf(MenuGroup(scopes), MenuGroup(kinds)),
        label = "Filter",
        title = "Filter",
        isFilled = false,
        icon = Icons.Rounded.FilterList,
        state = "${model.scope.label}, ${model.kinds.label}",
        badge = "$active".takeIf { active > 0 },
    )
}

/** Shows everything again. */
internal fun CalendarScreenModel.clearFilter() {
    onSetScope(CalendarScope.ALL)
    onSetKinds(CalendarKind.entries.toSet())
}
