/*
 * AnyStream
 * Copyright (C) 2027 AnyStream Maintainers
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
package anystream.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.VerticalAlignTop
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import anystream.models.api.TvRow
import anystream.presentation.calendar.toCalendarDay
import anystream.presentation.livetv.ClockText
import anystream.presentation.livetv.GuideCell
import anystream.presentation.livetv.GuideFilter
import anystream.presentation.livetv.GuideWindow
import anystream.presentation.livetv.LiveTvScreenModel
import anystream.presentation.livetv.Television
import anystream.presentation.livetv.TvAction
import anystream.presentation.livetv.TvActionType
import anystream.presentation.livetv.TvDetails
import anystream.presentation.livetv.at
import anystream.presentation.livetv.dayAndTimeText
import anystream.presentation.livetv.networkLogo
import anystream.presentation.livetv.spokenText
import anystream.presentation.livetv.text
import anystream.ui.components.BottomSheet
import anystream.ui.components.ChoiceChip
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.MenuRow
import anystream.ui.components.MessageBar
import anystream.ui.components.OverflowMenu
import anystream.ui.components.RoundIconButton
import anystream.ui.components.ScreenHeader
import anystream.ui.components.SheetTitle
import anystream.ui.components.StatusScreen
import anystream.ui.components.UpdatingBar
import anystream.ui.forms.FieldEnd
import anystream.ui.forms.FieldError
import anystream.ui.forms.QuestionDialog
import anystream.ui.forms.TextInput
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.BackHandler
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.fadesAtEnds
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.keepsFocusInside
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.rememberClockTime
import anystream.ui.util.screenMargin
import anystream.ui.util.scrollsToEnds
import anystream.ui.util.takesFocus
import coil3.compose.AsyncImage
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.minutes

/** With room for the buttons of the time in the header. */
private val WIDE_GUIDE = 600.dp
private val ROW_HEIGHT = 64.dp

/** A title can't be read in less. */
private val MIN_TEXT_WIDTH = 60.dp

/** A TV shows all of it at once. Elsewhere the rows can be moved. */
private val TELEVISION_WINDOW = 120.minutes
private val SCROLLED_WINDOW = 180.minutes

@Composable
internal fun LiveTvScreen(
    model: LiveTvScreenModel,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tv = model.tv
    val clock = rememberClockTime()
    LaunchedEffect(tv) { tv.keepCurrent() }
    DisposableEffect(tv) { onDispose(tv::dismiss) }
    BackHandler(tv.isEditing) { tv.goBack() }
    Box(modifier.fillMaxSize()) {
        if (tv.isEditing) ChannelEditorScreen(tv, clock) else GuideScreen(tv, clock, onBackClick)
        // Dialogs show their own.
        val message = tv.notice?.takeIf { tv.details == null && tv.question == null }?.text(clock)
        val bottom = PaddingValues(bottom = navigationBarHeight())
        val aboveKeyboard = Modifier.padding(bottom).consumeWindowInsets(bottom).imePadding()
        MessageBar(message, tv::dismissNotice, Modifier.align(Alignment.BottomCenter).then(aboveKeyboard))
    }
    tv.details?.let { DetailsSheet(tv, it, clock) }
    tv.question?.let { question ->
        QuestionDialog(
            title = question.title,
            text = question.text,
            confirm = question.confirm,
            onDismiss = tv::dismissQuestion,
            onConfirm = question.onConfirm,
            stay = question.stay,
        )
    }
}

@Composable
private fun GuideScreen(
    tv: Television,
    clock: ClockText,
    onBackClick: () -> Unit,
) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val isWide = maxWidth >= WIDE_GUIDE
    val isTelevision = LocalKeyFocus.current.isTelevision
    val window = tv.window(if (isTelevision) TELEVISION_WINDOW else SCROLLED_WINDOW)
    val rows = tv.rows(window)
    // All rows and the scale move together.
    val scroll = rememberScrollState()
    LaunchedEffect(tv) { snapshotFlow { tv.offset }.drop(1).collectLatest { scroll.scrollTo(0) } }
    BackHandler(tv.search != null) { tv.search = null }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Live TV", onBackClick) {
            // The focus starts in the guide, so nothing can have it before that is there.
            if (tv.isLoaded) {
                if (isWide && tv.hasChannels) TimeButtons(tv, window, scroll)
                GuideActions(tv)
            }
        }
        if (tv.isLoaded && !isWide && tv.hasChannels) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = screenMargin - Space.s),
                horizontalArrangement = Arrangement.spacedBy(Space.xxs),
                verticalAlignment = Alignment.CenterVertically,
            ) { TimeButtons(tv, window, scroll) }
        }
        tv.search?.let { SearchField(tv, it, label = "Search channels and programs until ${clock.at(window.end)}") }
        UpdatingBar(tv.isBusy, "Loading")
        if (tv.isOutdated) OutdatedRow(tv::retry)
        when {
            tv.isUnsupported -> EmptyState("This server needs an update for live TV.", Icons.Rounded.LiveTv)

            !tv.isLoaded && tv.hasFailed -> ErrorState("Couldn't load the guide.", tv::retry)

            !tv.isLoaded -> StatusScreen()

            !tv.hasChannels -> EmptyState(
                message = if (tv.canManage) "Create a channel from your libraries." else "There are no channels yet.",
                icon = Icons.Rounded.LiveTv,
                actionLabel = "New channel",
                onAction = tv::openEditor.takeIf { tv.canManage },
            )

            rows.isEmpty() -> EmptyState(
                message = if (tv.search.isNullOrBlank()) "All channels are hidden." else "Nothing found until ${clock.at(window.end)}.",
                icon = Icons.Rounded.Search,
            )

            else -> Guide(tv, rows, window, clock, scroll, isWide)
        }
    }
}

/** What is already there stays while the server doesn't answer. */
@Composable
private fun OutdatedRow(onRetry: () -> Unit) =
    Row(Modifier.fillMaxWidth().padding(horizontal = screenMargin), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = "Couldn't update the guide.",
            modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium,
        )
        TextButton(onClick = onRetry, modifier = Modifier.keepsFocus().heightIn(min = 48.dp)) { Text("Try again") }
    }

@Composable
private fun RowScope.TimeButtons(
    tv: Television,
    window: GuideWindow,
    scroll: ScrollState,
) {
    val today = tv.today
    val scope = rememberCoroutineScope()

    fun goToNow() {
        tv.goToNow()
        scope.launch { scroll.animateScrollTo(0) }
    }
    RoundIconButton(
        icon = Icons.Rounded.ChevronLeft,
        label = "Earlier",
        onClick = { tv.goEarlier(window) },
        isFilled = false,
        isEnabled = tv.canGoEarlier,
    )
    ChoiceChip("Now", tv.offset == 0, ::goToNow, Modifier.keepsFocus())
    RoundIconButton(
        icon = Icons.Rounded.ChevronRight,
        label = "Later",
        onClick = { tv.goLater(window) },
        isFilled = false,
        isEnabled = tv.canGoLater,
    )
    val days = tv.days.map { day -> MenuAction(day.toCalendarDay(today), isSelected = day == tv.day) { tv.goTo(day) } }
    OverflowMenu(
        groups = listOf(MenuGroup(days)),
        label = "Day",
        title = "Day",
        isFilled = false,
        icon = Icons.Rounded.CalendarToday,
        state = tv.day.toCalendarDay(today),
    )
}

@Composable
private fun RowScope.GuideActions(tv: Television) {
    val filters = tv.filters
    if (filters.size > 1) {
        val (groups, general) = filters
            .partition { it.type == GuideFilter.Type.GROUP }
            .let { (groups, general) -> groups.map { it.toAction(tv) } to general.map { it.toAction(tv) } }
        OverflowMenu(
            groups = listOf(MenuGroup(general), MenuGroup(groups, "Groups")).filter { it.actions.isNotEmpty() },
            label = "Filter",
            title = "Filter",
            isFilled = tv.filter != GuideFilter.ALL,
            icon = Icons.Rounded.FilterList,
            state = tv.filter.label,
        )
    }
    if (tv.hasChannels) {
        val isSearching = tv.search != null
        RoundIconButton(
            icon = if (isSearching) Icons.Rounded.Close else Icons.Rounded.Search,
            label = if (isSearching) "Close search" else "Search",
            onClick = { tv.search = if (isSearching) null else "" },
            isFilled = false,
        )
    }
    if (tv.canManage) OverflowMenu(listOf(MenuGroup(MenuAction("Manage channels", onClick = tv::openEditor))), isFilled = false)
}

private fun GuideFilter.toAction(tv: Television) = MenuAction(label, isSelected = this == tv.filter) { tv.choose(this) }

@Composable
private fun SearchField(
    tv: Television,
    query: String,
    label: String,
) {
    val field = remember { FocusRequester() }
    val softKeyboard = LocalSoftwareKeyboardController.current
    // Not when somebody comes back from another page.
    LaunchedEffect(Unit) { if (query.isEmpty()) field.requestFocus() }
    TextInput(
        value = query,
        onValueChange = { tv.search = it },
        name = label,
        end = FieldEnd(hasNext = false, onDone = { softKeyboard?.hide() }),
        keyboard = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
        modifier = Modifier
            .padding(horizontal = screenMargin)
            .padding(bottom = Space.xs)
            .keepsFocus()
            .focusRequester(field),
        example = label,
    )
}

@Composable
private fun Guide(
    tv: Television,
    rows: List<TvRow>,
    window: GuideWindow,
    clock: ClockText,
    scroll: ScrollState,
    isWide: Boolean,
) = BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = screenMargin)) {
    val isTelevision = LocalKeyFocus.current.isTelevision
    val channelWidth = if (isWide) 168.dp else 84.dp
    val minutes = (window.end - window.start) / 60_000
    val minMinuteWidth = if (isTelevision) 0.dp else 3.dp
    val minuteWidth = ((maxWidth - channelWidth) / minutes.toFloat()).coerceAtLeast(minMinuteWidth)
    val focus = remember { GuideFocus() }
    val lastChannel = tv.lastChannel(rows)
    // Later the list stays where the user has left it.
    val list = rememberLazyListState(rows.indexOfFirst { it.channel.id == lastChannel }.minus(1).coerceAtLeast(0))
    Column {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.height(Space.l)) {
            Text(
                text = tv.day.toCalendarDay(tv.today),
                modifier = Modifier.width(channelWidth),
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
            )
            Row(Modifier.horizontalScroll(scroll)) {
                window.marks.forEach { mark ->
                    Text(
                        text = clock.at(mark),
                        modifier = Modifier.width(minuteWidth * 30).padding(start = Space.xs),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
        }
        LazyColumn(
            state = list,
            contentPadding = PaddingValues(bottom = navigationBarHeight()),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .fadesAtEnds(list)
                .scrollsToEnds(list),
        ) {
            itemsIndexed(rows, key = { _, row -> row.channel.id }) { index, row ->
                GuideRow(
                    row = row,
                    cells = tv.cells(row, window),
                    now = tv.now,
                    clock = clock,
                    channelWidth = channelWidth,
                    minuteWidth = minuteWidth,
                    scroll = scroll,
                    focus = focus,
                    index = index,
                    isFirst = row.channel.id == lastChannel,
                ) { tv.select(row, it?.program) }
            }
        }
    }
}

/** Keeps the time below the focus when the programs of the next channel start at other times. */
@Stable
internal class GuideFocus {
    private val mounted = mutableMapOf<Int, MutableMap<GuideCell, FocusRequester>>()
    private var anchor: Long? = null

    @Composable
    fun cell(
        index: Int,
        cell: GuideCell,
    ): Modifier {
        val requester = remember { FocusRequester() }
        DisposableEffect(index, cell) {
            val cells = mounted.getOrPut(index) { mutableMapOf() }
            cells[cell] = requester
            onDispose {
                cells.remove(cell)
                if (cells.isEmpty()) mounted.remove(index)
            }
        }
        return Modifier.focusRequester(requester).onPreviewKeyEvent { event ->
            val direction = when (event.key) {
                Key.DirectionUp -> {
                    -1
                }

                Key.DirectionDown -> {
                    1
                }

                else -> {
                    if (event.key == Key.DirectionLeft || event.key == Key.DirectionRight) anchor = null
                    return@onPreviewKeyEvent false
                }
            }
            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            val target = anchor?.takeIf { it in cell } ?: cell.start
            anchor = target
            mounted[index + direction]
                ?.entries
                ?.find { target in it.key }
                ?.value
                ?.requestFocus() == true
        }
    }
}

/** @param isFirst whether the focus starts here, at what is on now. */
@Composable
internal fun GuideRow(
    row: TvRow,
    cells: List<GuideCell>,
    now: Long,
    clock: ClockText,
    channelWidth: Dp,
    minuteWidth: Dp,
    scroll: ScrollState,
    focus: GuideFocus,
    index: Int,
    isFirst: Boolean = false,
    onSelect: (GuideCell?) -> Unit,
) {
    val firstCell = if (isFirst) cells.find { now in it } ?: cells.firstOrNull() else null
    Row(Modifier.fillMaxWidth().height(ROW_HEIGHT)) {
        ChannelCell(row, isWide = channelWidth >= 120.dp, onClick = { onSelect(null) }, Modifier.width(channelWidth))
        Row(Modifier.keepsFocusInside().horizontalScroll(scroll)) {
            var left = 0.dp
            cells.forEach { cell ->
                val start = left
                val width = minuteWidth * ((cell.end - cell.start) / 60_000f)
                left += width
                key(cell.key) {
                    ProgramCell(
                        cell = cell,
                        now = now,
                        clock = clock,
                        spoken = cell.spokenText(row, now, clock),
                        start = start,
                        width = width,
                        scroll = scroll,
                        modifier = Modifier.keepsFocus(isFirst = cell === firstCell).then(focus.cell(index, cell)),
                        onClick = { onSelect(cell) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ChannelCell(
    row: TvRow,
    isWide: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val channel = row.channel
    val type = MaterialTheme.typography
    val spoken = row.spokenText()
    Surface(
        onClick = onClick,
        modifier = modifier
            .fillMaxHeight()
            .padding(end = 2.dp)
            .keepsFocus()
            .focusShape(Corners.small)
            .semantics { contentDescription = spoken },
        shape = Corners.small,
        color = colors.surfaceContainer,
    ) {
        Column(Modifier.fillMaxHeight().padding(horizontal = Space.xs), verticalArrangement = Arrangement.Center) {
            Row(horizontalArrangement = Arrangement.spacedBy(Space.xxs), verticalAlignment = Alignment.CenterVertically) {
                ChannelMark(networkLogo(channel.logoPath), channel.logo.takeIf { isWide }.orEmpty(), isSmall = true)
                Text(channel.number, maxLines = 1, style = type.labelMedium, color = colors.onSurfaceVariant)
                if (row.preference.favorite) Icon(Icons.Rounded.Star, contentDescription = null, modifier = Modifier.height(14.dp))
            }
            Text(
                text = channel.name,
                maxLines = if (isWide) 1 else 2,
                overflow = TextOverflow.Ellipsis,
                style = if (isWide) type.titleSmall else type.labelMedium,
            )
        }
    }
}

@Composable
private fun ProgramCell(
    cell: GuideCell,
    now: Long,
    clock: ClockText,
    spoken: String,
    start: Dp,
    width: Dp,
    scroll: ScrollState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val program = cell.program
    val isLive = program != null && now in program
    Surface(
        onClick = onClick,
        modifier = Modifier
            .width(width)
            .fillMaxHeight()
            .padding(end = 2.dp)
            .then(modifier)
            .focusShape(Corners.small)
            .semantics { contentDescription = spoken },
        shape = Corners.small,
        color = when {
            program == null -> Color.Transparent
            isLive -> colors.secondaryContainer
            else -> colors.surfaceContainer
        },
        contentColor = if (program == null) colors.onSurfaceVariant else colors.onSurface,
    ) {
        Box(Modifier.fillMaxSize()) {
            if (width >= MIN_TEXT_WIDTH) {
                Column(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        // The title of a long program stays in sight when its start isn't.
                        .offset {
                            val hidden = scroll.value - start.roundToPx()
                            IntOffset(hidden.coerceIn(0, (width - MIN_TEXT_WIDTH).roundToPx()), 0)
                        }.padding(horizontal = Space.xs),
                ) {
                    val type = MaterialTheme.typography
                    Text(cell.text, maxLines = 1, overflow = TextOverflow.Ellipsis, style = type.titleSmall)
                    if (program != null) {
                        Text(
                            text = listOfNotNull(clock.at(program.start), program.episode).joinToString(" · "),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = type.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
            }
            if (isLive) {
                val progress = ((now - cell.start).toFloat() / (cell.end - cell.start)).coerceIn(0f, 1f)
                Box(
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth(progress)
                        .height(3.dp)
                        .background(colors.primary),
                )
            }
        }
    }
}

@Composable
internal fun ChannelMark(
    url: String?,
    fallback: String,
    isSmall: Boolean,
) {
    var hasFailed by remember(url) { mutableStateOf(false) }
    if (url != null && !hasFailed) {
        AsyncImage(
            model = url,
            contentDescription = null,
            modifier = if (isSmall) Modifier.height(18.dp).width(36.dp) else Modifier.height(40.dp).width(110.dp),
            onError = { hasFailed = true },
        )
    } else if (fallback.isNotEmpty()) {
        val type = MaterialTheme.typography
        Text(fallback, maxLines = 1, style = if (isSmall) type.labelMedium else type.headlineMedium)
    }
}

private val TvAction.icon: ImageVector
    get() = when (type) {
        TvActionType.WATCH -> Icons.Rounded.PlayArrow
        TvActionType.START_OVER -> Icons.Rounded.Replay
        TvActionType.OPEN_TITLE -> Icons.Rounded.Info
        TvActionType.REMIND -> Icons.Rounded.Notifications
        TvActionType.FAVORITE -> if (isOn == true) Icons.Rounded.Star else Icons.Rounded.StarBorder
        TvActionType.HIDE -> Icons.Rounded.VisibilityOff
        TvActionType.MOVE -> Icons.Rounded.VerticalAlignTop
    }

@Composable
private fun DetailsSheet(
    tv: Television,
    details: TvDetails,
    clock: ClockText,
) {
    val channel = details.row.channel
    val program = details.program
    val time = program?.dayAndTimeText(tv.today, clock)
    BottomSheet(tv::dismiss) {
        if (details.isChannel || program == null) {
            val onNow = program?.let { "On now: ${it.title}" }
            val number = channel.number.takeIf(String::isNotBlank)?.let { "Channel $it" }
            SheetTitle(channel.name, listOfNotNull(number, onNow, channel.unavailable).joinToString(" · "))
        } else {
            SheetTitle(program.title, listOfNotNull(program.episode, time, channel.name, program.rating).joinToString(" · "))
        }
        tv.notice?.let { FieldError(it.text(clock), Modifier.padding(horizontal = Space.l).padding(bottom = Space.s)) }
        details.actions.forEachIndexed { index, action ->
            key(action.type) {
                MenuRow(
                    label = action.label,
                    icon = action.icon,
                    onClick = action.onClick,
                    modifier = Modifier.takesFocus(index == 0),
                    isSelected = action.isOn,
                    detail = action.detail,
                    isEnabled = !tv.isBusy,
                )
            }
        }
    }
}
