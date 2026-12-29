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
package anystream.ui.calendar

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.models.MetadataId
import anystream.models.api.CalendarKind
import anystream.models.api.NewEpisode
import anystream.presentation.calendar.CalendarAgenda
import anystream.presentation.calendar.CalendarDay
import anystream.presentation.calendar.CalendarItem
import anystream.presentation.calendar.CalendarMonth
import anystream.presentation.calendar.CalendarScreenModel
import anystream.presentation.calendar.CalendarState
import anystream.presentation.calendar.CalendarView
import anystream.presentation.calendar.toCalendarDay
import anystream.presentation.newepisodes.NewEpisodesScreenModel
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlinx.datetime.plus
import kotlin.time.Instant

/** A Saturday. */
internal val today = LocalDate(2026, 1, 10)

internal fun release(
    date: LocalDate,
    title: String,
    details: String = "S1 · E2 · Pilot",
    kind: CalendarKind = CalendarKind.EPISODE,
    state: CalendarState = if (date < today) CalendarState.AVAILABLE else CalendarState.UPCOMING,
    status: String = state.label,
    tag: String? = null,
    isNew: Boolean = false,
) = CalendarItem(
    key = "$date/$title",
    kind = kind,
    date = date,
    title = title,
    details = details,
    tag = tag,
    state = state,
    status = status,
    isNew = isNew,
    isMine = false,
    opens = MetadataId(title),
    posterId = MetadataId(title),
)

internal fun newEpisode(number: Int) =
    NewEpisode(
        metadataId = MetadataId("new$number"),
        title = "Pilot",
        showId = MetadataId("show$number"),
        showTitle = "New show $number",
        season = 1,
        episode = 1,
        arrivedAt = Instant.fromEpochSeconds(0),
        isNew = true,
    )

private fun january(day: Int) = LocalDate(2026, 1, day)

private val releases = listOf(
    release(january(6), "The Quiet Coast", "S1 · E1 · Low Tide", tag = "Season premiere"),
    release(january(8), "Harbor Lights", "S2 · E1–E8", state = CalendarState.DOWNLOADING, status = "3 of 8 available"),
    release(january(9), "Northern Line", "Digital", CalendarKind.MOVIE, CalendarState.MISSING),
    release(january(10), "Paper Moons", "S3 · E4 · The Letter", state = CalendarState.AVAILABLE, isNew = true),
    release(january(10), "The Long Way Home", "Digital · Disc", CalendarKind.MOVIE, CalendarState.MONITORED),
    release(january(13), "The Quiet Coast", "S1 · E2 · Undertow"),
    release(january(16), "Low Season", "S1 · E1 · Arrivals", tag = "Season premiere"),
    release(january(16), "Second Sun", "In cinemas", CalendarKind.MOVIE),
    release(january(16), "Harbor Lights", "S2 · E9 · Fog"),
    release(
        january(16),
        "A Title That Is Long Enough to Need More Than One Line on a Phone",
        "S4 · E10 · And So Is the Name of Its Last Episode",
    ),
    release(january(16), "Paper Moons", "S3 · E5 · The Answer", tag = "Season finale"),
    release(january(16), "Winter Garden", "Disc", CalendarKind.MOVIE),
    release(january(20), "The Quiet Coast", "S1 · E3 · Slack Water"),
    release(january(30), "Glass Harbor", "In cinemas", CalendarKind.MOVIE),
    release(LocalDate(2026, 2, 3), "The Quiet Coast", "S1 · E5 · Spring Tide"),
)

/** A calendar that reacts like the one of the presenter. */
internal class CalendarOnScreen(
    view: CalendarView? = null,
    newEpisodes: List<NewEpisode> = emptyList(),
    releases: List<CalendarItem> = anystream.ui.calendar.releases,
) {
    val opened = mutableListOf<MetadataId>()

    var model by mutableStateOf(
        CalendarScreenModel(
            newEpisodes = NewEpisodesScreenModel(newEpisodes),
            today = today,
            view = view,
            days = releases.groupBy { it.date },
            months = (0..11).associate {
                YearMonth(2025, 10).plus(it, DateTimeUnit.MONTH) to CalendarMonth(isLoaded = true, nextDate = january(30))
            },
            agenda = CalendarAgenda(releases.toDays().filter { it.date >= today }),
            onSetView = { change { copy(view = it) } },
            onSetScope = { change { copy(scope = it) } },
            onSetKinds = { change { copy(kinds = it) } },
            onSelect = { change { copy(selected = it) } },
            onMoveMonths = { change { copy(selected = selected.plus(it, DateTimeUnit.MONTH)) } },
            onMoveWeeks = { change { copy(selected = selected.plus(it, DateTimeUnit.WEEK)) } },
            onToday = { change { copy(selected = today) } },
        ),
    )

    fun change(change: CalendarScreenModel.() -> CalendarScreenModel) {
        model = model.change()
    }
}

internal fun List<CalendarItem>.toDays(): List<CalendarDay> =
    groupBy { it.date }.map { (date, items) -> CalendarDay(date, date.toCalendarDay(today), items) }
