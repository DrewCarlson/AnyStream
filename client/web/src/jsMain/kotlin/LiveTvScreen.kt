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
package anystream

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.ContextMenuItem
import anystream.components.Dialog
import anystream.components.DialogError
import anystream.components.EmptyAction
import anystream.components.EmptyState
import anystream.components.ErrorBar
import anystream.components.ErrorState
import anystream.components.IconButton
import anystream.components.OverflowMenu
import anystream.components.PageHeader
import anystream.components.activity.BiIcon
import anystream.components.settings.AskBeforeUnload
import anystream.components.settings.QuestionFrame
import anystream.models.api.TvRow
import anystream.presentation.calendar.toCalendarDay
import anystream.presentation.livetv.ClockText
import anystream.presentation.livetv.GuideCell
import anystream.presentation.livetv.GuideFilter
import anystream.presentation.livetv.GuideWindow
import anystream.presentation.livetv.LiveTvScreenModel
import anystream.presentation.livetv.Television
import anystream.presentation.livetv.TimeZones
import anystream.presentation.livetv.TvDetails
import anystream.presentation.livetv.at
import anystream.presentation.livetv.dayAndTimeText
import anystream.presentation.livetv.networkLogo
import anystream.presentation.livetv.spokenText
import anystream.presentation.livetv.text
import anystream.presentation.statistics.toClock
import anystream.screens.settings.HoldUnsavedChanges
import anystream.util.browserZoneId
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Img
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import kotlin.time.Duration.Companion.minutes

private const val ADDRESS = "/live-tv"
private val WINDOW = 180.minutes
private val webClock: ClockText = { it.toClock() }

/** Older browsers don't know the list, then only the most likely ones are offered. */
private fun browserZones(): List<String> {
    val intl = js("Intl")
    if (intl.supportedValuesOf == undefined) return emptyList()
    return intl.supportedValuesOf("timeZone").unsafeCast<Array<String>>().toList()
}

@Composable
internal fun LiveTvScreen(model: LiveTvScreenModel) {
    val tv = model.tv
    remember(tv) { tv.timeZones = TimeZones(browserZoneId(), ::browserZones) }
    LaunchedEffect(tv) { tv.keepCurrent() }
    HoldUnsavedChanges(tv.hasUnsavedChanges, ADDRESS, onDiscard = tv::closeEditor)
    AskBeforeUnload(tv.hasUnsavedChanges)
    DisposableEffect(tv) {
        onDispose {
            tv.dismiss()
            // Its link leads to the guide.
            if (!tv.hasUnsavedChanges) tv.closeEditor()
        }
    }
    Div({ classes("as-list-page", "as-tv-page") }) {
        if (tv.isEditing) ChannelEditorPage(tv, webClock) else GuidePage(tv)
        NoticeBar(tv)
    }
    tv.details?.let { DetailsDialog(tv, it) }
    tv.question?.let { question ->
        QuestionFrame(
            title = question.title,
            text = question.text,
            confirm = question.confirm,
            cancel = question.stay,
            onConfirm = question.onConfirm,
            onDismiss = tv::dismissQuestion,
        )
    }
}

/** What didn't work on the page, which doesn't move for it. */
@Composable
private fun NoticeBar(tv: Television) {
    // Dialogs show their own.
    val notice = tv.notice?.takeIf { tv.details == null && tv.question == null } ?: return
    Div({
        classes("as-tv-notice")
        attr("role", "alert")
    }) {
        Span { Text(notice.text(webClock)) }
        IconButton("bi-x-lg", "Dismiss") { tv.dismissNotice() }
    }
}

@Composable
private fun GuidePage(tv: Television) {
    val window = tv.window(WINDOW)
    val rows = tv.rows(window)
    PageHeader("Live TV") {
        if (tv.isLoaded) {
            if (tv.hasChannels) TimeButtons(tv, window)
            GuideActions(tv)
        }
    }
    Div({ classes("as-list-body") }) { GuideContent(tv, rows, window) }
}

@Composable
private fun GuideContent(
    tv: Television,
    rows: List<TvRow>,
    window: GuideWindow,
) {
    tv.search?.let { query ->
        val label = "Search channels and programs until ${webClock.at(window.end)}"
        Input(InputType.Search) {
            classes("form-control", "as-tv-search")
            attr("aria-label", label)
            placeholder(label)
            value(query)
            onInput { tv.search = it.value }
            ref { element ->
                if (query.isEmpty()) element.focus()
                onDispose { }
            }
        }
    }
    if (tv.isOutdated) ErrorBar("Couldn't update the guide.", onRetry = tv::retry)
    when {
        tv.isUnsupported -> EmptyState("bi-tv", "This server needs an update for live TV")

        !tv.isLoaded && tv.hasFailed -> ErrorState("Couldn't load the guide", onRetry = tv::retry)

        !tv.isLoaded -> Div({
            classes("as-loading")
            attr("role", "status")
            attr("aria-label", "Loading")
        }) { Div({ classes("spinner-border") }) }

        !tv.hasChannels -> EmptyState(
            icon = "bi-tv",
            title = "There are no channels yet",
            body = "Create one from your libraries.".takeIf { tv.canManage },
            action = EmptyAction("New channel", onClick = tv::openEditor).takeIf { tv.canManage },
        )

        rows.isEmpty() -> EmptyState(
            icon = "bi-search",
            title = if (tv.search.isNullOrBlank()) "All channels are hidden" else "Nothing found until ${webClock.at(window.end)}",
        )

        else -> Guide(tv, rows, window)
    }
}

@Composable
private fun TimeButtons(
    tv: Television,
    window: GuideWindow,
) {
    val today = tv.today
    IconButton("bi-chevron-left", "Earlier", isEnabled = tv.canGoEarlier) { tv.goEarlier(window) }
    Button({
        classes("as-btn-ghost")
        type(ButtonType.Button)
        if (tv.offset == 0) disabled()
        onClick { tv.goToNow() }
    }) { Text("Now") }
    IconButton("bi-chevron-right", "Later", isEnabled = tv.canGoLater) { tv.goLater(window) }
    val days = tv.days.map { day ->
        ContextMenuItem.action(day.toCalendarDay(today), icon = "bi-check".takeIf { day == tv.day }) { tv.goTo(day) }
    }
    OverflowMenu(listOf(days), label = "Day: ${tv.day.toCalendarDay(today)}", icon = "bi-calendar")
}

@Composable
private fun GuideActions(tv: Television) {
    val filters = tv.filters
    if (filters.size > 1) {
        val (groups, general) = filters.partition { it.type == GuideFilter.Type.GROUP }
        OverflowMenu(
            groups = listOf(general, groups).filter { it.isNotEmpty() }.map { part -> part.map { it.toItem(tv) } },
            label = if (tv.filter == GuideFilter.ALL) "Filter" else "Filter: ${tv.filter.label}",
            icon = "bi-sliders",
            isActive = tv.filter != GuideFilter.ALL,
        )
    }
    if (tv.hasChannels) {
        val isSearching = tv.search != null
        IconButton(if (isSearching) "bi-x-lg" else "bi-search", if (isSearching) "Close search" else "Search") {
            tv.search = if (isSearching) null else ""
        }
    }
    if (tv.canManage) OverflowMenu(listOf(listOf(ContextMenuItem.action("Manage channels", onClick = tv::openEditor))))
}

private fun GuideFilter.toItem(tv: Television) =
    ContextMenuItem.action(label, icon = "bi-check".takeIf { this == tv.filter }) { tv.choose(this) }

@Composable
private fun Guide(
    tv: Television,
    rows: List<TvRow>,
    window: GuideWindow,
) {
    Div({ classes("as-tv-guide") }) {
        Div({ classes("as-tv-row", "as-tv-scale") }) {
            Div({ classes("as-tv-channel") }) { Text(tv.day.toCalendarDay(tv.today)) }
            Div({ classes("as-tv-programs") }) { window.marks.forEach { mark -> Span { Text(webClock.at(mark)) } } }
        }
        rows.forEach { row -> key(row.channel.id) { GuideRow(tv, row, window) } }
    }
}

@Composable
private fun GuideRow(
    tv: Television,
    row: TvRow,
    window: GuideWindow,
) {
    val channel = row.channel
    Div({
        classes("as-tv-row")
        attr("role", "group")
        attr("aria-label", channel.name)
    }) {
        Button({
            classes("as-tv-channel")
            type(ButtonType.Button)
            attr("aria-label", row.spokenText())
            onClick { tv.select(row, null) }
        }) {
            Div({ classes("as-tv-detail") }) {
                ChannelMark(networkLogo(channel.logoPath), channel.logo)
                Text(channel.number)
                if (row.preference.favorite) BiIcon("bi-star-fill")
            }
            Div({ classes("as-tv-title") }) { Text(channel.name) }
        }
        Div({ classes("as-tv-programs") }) {
            tv.cells(row, window).forEach { cell -> key(cell.key) { ProgramButton(tv, row, cell) } }
        }
    }
}

@Composable
private fun ProgramButton(
    tv: Television,
    row: TvRow,
    cell: GuideCell,
) {
    val program = cell.program
    val isLive = program != null && tv.now in program
    Button({
        classes("as-tv-program")
        if (isLive) classes("is-live")
        if (program == null) classes("is-gap")
        type(ButtonType.Button)
        attr("aria-label", cell.spokenText(row, tv.now, webClock))
        attr("style", "flex: ${(cell.end - cell.start) / 1000} 1 0")
        if (program != null) title("${program.title}, ${webClock.at(program.start)} – ${webClock.at(program.end)}")
        onClick { tv.select(row, program) }
    }) {
        Div({ classes("as-tv-text") }) {
            Div({ classes("as-tv-title") }) { Text(cell.text) }
            if (program != null) {
                Div({ classes("as-tv-detail") }) { Text(listOfNotNull(webClock.at(program.start), program.episode).joinToString(" · ")) }
            }
        }
        if (isLive) {
            val percent = (100 * (tv.now - cell.start) / (cell.end - cell.start)).coerceIn(0, 100)
            Div({
                classes("as-tv-progress")
                attr("style", "width: $percent%")
            })
        }
    }
}

@Composable
internal fun ChannelMark(
    url: String?,
    fallback: String,
) {
    var hasFailed by remember(url) { mutableStateOf(false) }
    if (url == null || hasFailed) {
        Span({ classes("as-tv-mark") }) { Text(fallback) }
    } else {
        Img(src = url, alt = "") {
            classes("as-tv-mark")
            attr("referrerpolicy", "no-referrer")
            attr("loading", "lazy")
            addEventListener("error") { hasFailed = true }
        }
    }
}

@Composable
private fun DetailsDialog(
    tv: Television,
    details: TvDetails,
) {
    val channel = details.row.channel
    val program = details.program
    val isChannel = details.isChannel || program == null
    Dialog(if (isChannel) channel.name else program.title, onClose = tv::dismiss) {
        val description = if (isChannel) {
            val number = channel.number.takeIf(String::isNotBlank)?.let { "Channel $it" }
            listOfNotNull(number, program?.let { "On now: ${it.title}" }, channel.unavailable)
        } else {
            listOfNotNull(program.episode, program.dayAndTimeText(tv.today, webClock), channel.name, program.rating)
        }
        if (description.isNotEmpty()) P { Text(description.joinToString(" · ")) }
        tv.notice?.let { DialogError(it.text(webClock)) }
        Div({ classes("as-tv-actions") }) {
            details.actions.forEachIndexed { index, action ->
                key(action.type) {
                    Button({
                        classes(if (index == 0) "as-btn-primary" else "as-btn-secondary")
                        type(ButtonType.Button)
                        if (tv.isBusy) disabled()
                        action.isOn?.let { attr("aria-pressed", it.toString()) }
                        onClick { action.onClick() }
                    }) {
                        if (action.isOn == true) BiIcon("bi-check-lg")
                        Text(action.label)
                    }
                    action.detail?.let { P({ classes("as-tv-detail") }) { Text(it) } }
                }
            }
        }
    }
}
