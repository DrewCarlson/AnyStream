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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.Avatar
import anystream.components.DialogFrame
import anystream.components.activity.BiIcon
import anystream.models.api.StatsKind
import anystream.models.api.StatsPlay
import anystream.presentation.statistics.DayTimeline
import anystream.presentation.statistics.StatsAction
import anystream.presentation.statistics.StatsContent
import anystream.presentation.statistics.StatsHistory
import anystream.presentation.statistics.StatsPageModel
import anystream.presentation.statistics.StatsRange
import anystream.presentation.statistics.StatsText
import anystream.presentation.statistics.byDay
import anystream.presentation.statistics.counted
import anystream.presentation.statistics.detail
import anystream.presentation.statistics.facts
import anystream.presentation.statistics.heading
import anystream.presentation.statistics.label
import anystream.presentation.statistics.line
import anystream.presentation.statistics.timeText
import anystream.presentation.statistics.toAmount
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.css.left
import org.jetbrains.compose.web.css.percent
import org.jetbrains.compose.web.css.width
import org.jetbrains.compose.web.dom.B
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.DDescription
import org.jetbrains.compose.web.dom.DList
import org.jetbrains.compose.web.dom.DTerm
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.ElementScope
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.H4
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Small
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul
import org.w3c.dom.HTMLButtonElement

/** @param isTitleShown whether they are of different titles. */
@Composable
internal fun StatsPlayList(
    plays: List<StatsPlay>,
    isServer: Boolean,
    isTitleShown: Boolean = true,
    onOpen: (StatsPlay) -> Unit,
) {
    Ul({ classes("as-stats-list") }) {
        plays.forEach { play ->
            key(play.id) {
                Li {
                    Button({
                        classes("as-stats-item")
                        type(ButtonType.Button)
                        attr(KEY, "play-${play.id}")
                        onClick { onOpen(play) }
                    }) {
                        if (isTitleShown) StatsPoster(play.titleId, play.kind, play.heading, play.exists)
                        Span({ classes("as-stats-item-text") }) {
                            val line = play.line(isServer)
                            if (isTitleShown || line.isEmpty()) B { Text(play.heading) }
                            if (line.isNotEmpty()) {
                                if (isTitleShown) {
                                    Small { Text(line) }
                                } else {
                                    Span { Text(line) }
                                }
                            }
                        }
                        Span({ classes("as-stats-item-value") }) {
                            Text(play.timeText())
                            Small { Text(play.played.toAmount()) }
                        }
                    }
                }
            }
        }
    }
}

/** With the total of each day, which leads to the day. */
@Composable
internal fun HistoryDays(
    history: StatsHistory,
    model: StatsPageModel,
    isTitleShown: Boolean = true,
) {
    val days = remember(history.plays, history.days, model.today) { history.byDay(model.today) }
    days.forEach { day ->
        key(day.date) {
            Section({ classes("as-stats-day") }) {
                val heading = @Composable {
                    Button({
                        type(ButtonType.Button)
                        attr(KEY, "history-${day.date}")
                        onClick { model.onAction(StatsAction.OpenRange(StatsRange.Day(day.date))) }
                    }) { Text(day.label) }
                    Small { Text(day.total) }
                }
                // Of a title they are in a card that has its own heading.
                if (isTitleShown) H3 { heading() } else H4 { heading() }
                StatsPlayList(day.plays, showsUsers(model), isTitleShown) { model.onAction(StatsAction.OpenPlay(it)) }
            }
        }
    }
    ShowMore(history.paging, model.onAction)
}

/** Of a person it is already in the title. */
internal fun showsUsers(model: StatsPageModel): Boolean = model.isServer && model.person == null

@Composable
internal fun StatsHistoryPage(
    model: StatsPageModel,
    content: StatsContent.History,
) {
    val history = content.history
    if (history.plays.isEmpty()) {
        NothingFits(model)
        return
    }
    P({ classes("as-stats-count") }) { Text("${history.total.plays.counted("play")} · ${history.total.time.toAmount()}") }
    Div({ classes("as-stats-card") }) { HistoryDays(history, model) }
}

/** A line for each kind, or for each person on the server. */
@Composable
internal fun StatsTimeline(
    timeline: DayTimeline,
    onOpen: (StatsPlay) -> Unit,
) {
    val tips = LocalChartTips.current
    val keys = rememberChartKeys(IN_A_ROW)
    Div({
        classes("as-stats-timeline")
        attr("role", "group")
        attr("aria-label", "When it was played")
        keys.attach(this)
    }) {
        timeline.rows.forEach { row ->
            key(row.kind, row.user?.id) {
                val user = row.user
                val name = user?.displayName ?: row.kind?.label.orEmpty()
                Span({
                    classes("as-stats-timeline-label")
                    attr("title", name)
                }) {
                    if (user == null) BiIcon(row.kind.icon) else Avatar(user.displayName, 22, user.avatarColor)
                    Span({ classes("visually-hidden") }) { Text(name) }
                }
                Div({ classes("as-stats-timeline-track") }) {
                    timeline.ticks.forEach { tick -> Div({ style { left((tick.position * 100).percent) } }) }
                    row.bars.forEach { bar ->
                        key(bar.play.id) {
                            Button({
                                classes((bar.play.kind ?: StatsKind.SHOWS).colorClass)
                                style {
                                    left((bar.start * 100).percent)
                                    width(((bar.end - bar.start) * 100).percent)
                                }
                                chartMark(tips, "timeline-${bar.play.id}", bar.tip) { onOpen(bar.play) }
                            })
                        }
                    }
                }
            }
        }
        Span()
        Div({
            classes("as-stats-timeline-ticks")
            attr("aria-hidden", "true")
        }) {
            timeline.ticks.forEach { tick -> Span({ style { left((tick.position * 100).percent) } }) { Text(tick.label) } }
        }
    }
}

/** For a button that takes the place of the one that was pressed. */
@Composable
private fun ElementScope<HTMLButtonElement>.TakeFocus() {
    DisposableEffect(Unit) {
        scopeElement.focus()
        onDispose { }
    }
}

/** Everything that is known about an entry. */
@Composable
internal fun PlayDialog(
    play: StatsPlay,
    model: StatsPageModel,
) {
    var isRemoving by remember(play.id) { mutableStateOf(false) }
    var wasRemoving by remember(play.id) { mutableStateOf(false) }

    fun close() = model.onAction(StatsAction.ClosePlay)
    DialogFrame(play.heading, ::close, { classes("as-stats-play") }) {
        Div({ classes("as-dialog-content") }) {
            Div({ classes("as-stats-play-header") }) {
                StatsPoster(play.titleId, play.kind, play.heading, play.exists)
                Div {
                    H2 { Text(play.heading) }
                    play.detail?.let { P { Text(it) } }
                }
            }
            if (isRemoving) {
                P { Text("Remove this from your history and statistics? This can't be undone.") }
                Div({ classes("as-dialog-actions") }) {
                    Button({
                        classes("as-btn-secondary")
                        type(ButtonType.Button)
                        onClick { isRemoving = false }
                    }) {
                        TakeFocus()
                        Text("Cancel")
                    }
                    Button({
                        classes("as-btn-primary")
                        type(ButtonType.Button)
                        onClick { model.onAction(StatsAction.RemovePlay(play)) }
                    }) { Text(StatsText.REMOVE) }
                }
                return@Div
            }
            DList({ classes("as-stats-facts") }) {
                play.facts(model.isServer).forEach { fact ->
                    Div {
                        DTerm { Text(fact.label) }
                        DDescription { Text(fact.value) }
                    }
                }
            }
            Div({ classes("as-dialog-actions") }) {
                if (!model.isServer) {
                    Button({
                        classes("as-btn-ghost")
                        type(ButtonType.Button)
                        onClick {
                            isRemoving = true
                            wasRemoving = true
                        }
                    }) {
                        if (wasRemoving) TakeFocus()
                        Text(StatsText.REMOVE)
                    }
                }
                if (model.place.titleId != play.titleId) {
                    Button({
                        classes("as-btn-secondary")
                        type(ButtonType.Button)
                        onClick { model.onAction(StatsAction.OpenTitle(play.titleId, withAllPlays = true)) }
                    }) { Text(StatsText.ALL_PLAYS) }
                }
                Button({
                    classes("as-btn-secondary")
                    type(ButtonType.Button)
                    onClick { close() }
                }) { Text("Close") }
            }
        }
    }
}
