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
package anystream.presentation.calendar

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.client.CalendarChoice
import anystream.client.findFirstDayOfWeek
import anystream.models.MetadataId
import anystream.models.api.CalendarKind
import anystream.models.api.CalendarResponse
import anystream.models.api.CalendarScope
import anystream.models.api.Notification
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.newepisodes.NewEpisodesScreenPresenter
import anystream.presentation.newepisodes.NewEpisodesScreenProps
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.client.call.NoTransformationFoundException
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.YearMonth
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlinx.datetime.yearMonth
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** So many days with releases are in the agenda from the start, when there are as many. */
private const val AGENDA_DAYS = 5

/** A scan reports many changes in a row. */
private val CHANGE_DEBOUNCE = 5.seconds

/** Devices that sleep stop to wait, and the time zone can change. */
private val DAY_CHECK = 10.minutes

data class CalendarScreenProps(
    val lastLoaded: LastLoaded = LastLoaded(),
    /** Whether the user can see it, the calendar is loaded again when they return. */
    val isVisible: Boolean = true,
    val clock: Clock = Clock.System,
    val zone: () -> TimeZone = { TimeZoneContext.System.currentTimeZone() },
    val firstDayOfWeek: DayOfWeek = findFirstDayOfWeek(),
)

/** When movies and episodes come out, together with the list of the episodes that have arrived. */
@SingleIn(AppScope::class)
@Inject
class CalendarScreenPresenter(
    private val client: AnyStreamClient,
    private val newEpisodesScreenPresenter: NewEpisodesScreenPresenter,
) : Presenter<CalendarScreenProps, CalendarScreenModel> {
    private class LoadedMonth(
        val response: CalendarResponse?,
        val round: Int,
        val hasFailed: Boolean = false,
    )

    /** Stays while pages are open above the calendar. */
    private class Content(
        choice: CalendarChoice,
        today: LocalDate,
    ) {
        var today by mutableStateOf(today)
            private set
        var view by mutableStateOf(CalendarView.entries.firstOrNull { it.name == choice.view })
        var scope by mutableStateOf(choice.knownScope)
            private set
        var kinds by mutableStateOf(choice.knownKinds)
            private set
        var selected by mutableStateOf(today)
        var isSupported by mutableStateOf(true)

        /** Whether the server has answered for any month, so it isn't an older one. */
        var hasAnswered = false
        val months = mutableStateMapOf<YearMonth, LoadedMonth>()

        /** Months that were loaded in an earlier round are loaded again when they're needed. */
        var round by mutableIntStateOf(0)

        /** The first day of the agenda, and the months that it has. Those in between have no releases. */
        var agendaStart by mutableStateOf(today)
        var agendaMonths by mutableStateOf(setOf(today.yearMonth))

        val choice get() = CalendarChoice(view?.name, scope.name, kinds.map { it.name })

        fun needed(): List<YearMonth> {
            val month = selected.yearMonth
            return (listOf(month, month.plus(1, DateTimeUnit.MONTH), month.minus(1, DateTimeUnit.MONTH)) + agendaMonths).distinct()
        }

        fun changeToday(date: LocalDate) {
            if (date == today) return
            if (selected == today) selected = date
            if (agendaStart == today) agendaStart = date
            agendaMonths += date.yearMonth
            today = date
        }

        fun filter(
            scope: CalendarScope = this.scope,
            kinds: Set<CalendarKind> = this.kinds,
        ) {
            if (kinds.isEmpty() || (scope == this.scope && kinds == this.kinds)) return
            this.scope = scope
            this.kinds = kinds
            months.clear()
            agendaStart = today
            agendaMonths = setOf(today.yearMonth)
        }

        private fun releaseDays(): List<LocalDate> = agendaMonths.flatMap { months[it]?.response?.entries.orEmpty() }.map { it.date }

        val nextInAgenda: LocalDate? get() = months[agendaMonths.max()]?.response?.nextDate

        /** The last day with releases before the agenda, which can be in a month that it has already. */
        val previousInAgenda: LocalDate?
            get() = releaseDays().filter { it < agendaStart }.maxOrNull() ?: months[agendaMonths.min()]?.response?.previousDate

        fun extendAgenda() {
            agendaMonths += (nextInAgenda ?: return).yearMonth
        }

        fun extendAgendaBack() {
            val month = (previousInAgenda ?: return).yearMonth
            agendaMonths += month
            agendaStart = month.firstDay
        }

        /** Few releases wouldn't fill the screen, so that nobody could scroll to the next ones. */
        val isAgendaShort: Boolean
            get() {
                val last = agendaMonths.max()
                return months[last]?.let { it.round == round && !it.hasFailed } == true &&
                    nextInAgenda != null && releaseDays().filter { it >= agendaStart }.toSet().size < AGENDA_DAYS
            }
    }

    @Composable
    override fun model(props: CalendarScreenProps): CalendarScreenModel {
        val clock by rememberUpdatedState(props.clock)
        val zone by rememberUpdatedState(props.zone)

        fun today() = clock.now().toLocalDateTime(zone()).date
        val content = remember {
            (props.lastLoaded.content as? Content)?.apply {
                changeToday(today())
                round += 1
            } ?: Content(client.calendarPreferences.read(), today()).also { props.lastLoaded.content = it }
        }
        val listMemory = remember { props.lastLoaded.at("new-episodes") }
        val newEpisodes = newEpisodesScreenPresenter.model(NewEpisodesScreenProps(listMemory))
        val onReloadList by rememberUpdatedState(newEpisodes.onRetry)

        fun reload() {
            content.round += 1
            onReloadList()
        }

        var wasHidden by remember { mutableStateOf(false) }
        LaunchedEffect(props.isVisible) {
            if (!props.isVisible) {
                wasHidden = true
                return@LaunchedEffect
            }
            content.changeToday(today())
            if (wasHidden) reload()
            wasHidden = false
            while (true) {
                val tomorrow = content.today.plus(1, DateTimeUnit.DAY).atStartOfDayIn(zone())
                delay((tomorrow - clock.now()).coerceIn(1.seconds, DAY_CHECK))
                val before = content.today
                content.changeToday(today())
                if (content.today != before) reload()
            }
        }
        LaunchedEffect(content) { followChanges { content.round += 1 } }

        val needed = content.needed()
        LaunchedEffect(content, needed, content.scope, content.kinds, content.round, content.isSupported, props.isVisible) {
            if (props.isVisible && content.isSupported) load(content, needed)
        }
        LaunchedEffect(content.isAgendaShort, content.agendaMonths) {
            if (content.isAgendaShort) content.extendAgenda()
        }

        fun change(change: Content.() -> Unit) {
            content.change()
            client.calendarPreferences.save(content.choice)
        }

        val newIds = remember(newEpisodes.episodes) {
            newEpisodes.episodes
                .orEmpty()
                .filter { it.isNew }
                .map { it.metadataId }
                .toSet()
        }
        val months = content.months.toMap()
        val days = remember(months, content.today, newIds) { months.toDays(content.today, newIds) }
        return CalendarScreenModel(
            newEpisodes = newEpisodes,
            isSupported = content.isSupported,
            today = content.today,
            firstDayOfWeek = props.firstDayOfWeek,
            view = content.view,
            scope = content.scope,
            kinds = content.kinds,
            selected = content.selected,
            days = days,
            months = months.mapValues { (_, month) ->
                CalendarMonth(
                    isLoaded = month.response != null,
                    hasFailed = month.response == null && month.hasFailed && month.round == content.round,
                    nextDate = month.response?.nextDate,
                )
            },
            agenda = content.agenda(days),
            onSetView = { change { view = it } },
            onSetScope = { change { filter(scope = it) } },
            onSetKinds = { change { filter(kinds = it) } },
            onSelect = { content.selected = it },
            onMoveMonths = { content.selected = content.selected.plus(it, DateTimeUnit.MONTH) },
            onMoveWeeks = { content.selected = content.selected.plus(it, DateTimeUnit.WEEK) },
            onToday = { content.selected = content.today },
            onLoadEarlier = content::extendAgendaBack,
            onLoadLater = content::extendAgenda,
            onRetry = { content.round += 1 },
        )
    }

    private fun Map<YearMonth, LoadedMonth>.toDays(
        today: LocalDate,
        newIds: Set<MetadataId>,
    ): Map<LocalDate, List<CalendarItem>> =
        entries
            .sortedBy { it.key }
            .flatMap { (_, month) ->
                month.response
                    ?.entries
                    .orEmpty()
                    .toItems(today, newIds)
            }.groupBy { it.date }

    private fun Content.agenda(days: Map<LocalDate, List<CalendarItem>>): CalendarAgenda {
        val loaded = agendaMonths.mapNotNull { months[it] }
        val isLoading = agendaMonths.any { months[it]?.round != round } || isAgendaShort
        val last = agendaMonths.max().lastDay
        val shown = days
            .filterKeys { it in agendaStart..last && it.yearMonth in agendaMonths }
            .map { (date, items) -> CalendarDay(date, date.toCalendarDay(today), items) }
        return CalendarAgenda(
            days = shown.takeUnless { it.isEmpty() && (isLoading || loaded.none { month -> month.response != null }) },
            hasEarlier = previousInAgenda != null,
            hasLater = nextInAgenda != null,
            isLoading = isLoading,
            hasFailed = !isLoading && loaded.any { it.hasFailed },
        )
    }

    /** The first one is what the user is looking at. */
    private suspend fun load(
        content: Content,
        needed: List<YearMonth>,
    ) {
        val missing = needed.filter { content.months[it]?.round != content.round }
        val first = missing.firstOrNull() ?: return
        load(content, first)
        if (content.isSupported) coroutineScope { (missing - first).forEach { launch { load(content, it) } } }
    }

    private suspend fun load(
        content: Content,
        month: YearMonth,
    ) {
        val round = content.round
        val response = try {
            client.calendar
                .get(month.firstDay, month.lastDay, content.scope, content.kinds)
                .also { content.hasAnswered = true }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (e.isUnknownAddress && !content.hasAnswered) content.isSupported = false
            null
        }
        content.months[month] = LoadedMonth(response ?: content.months[month]?.response, round, hasFailed = response == null)
    }

    /** Older servers answer unknown paths with the web client. */
    private val Throwable.isUnknownAddress: Boolean
        get() = this is NoTransformationFoundException ||
            (this is AnyStreamClientException && response?.status == HttpStatusCode.NotFound)

    /** Only some users are told about them. */
    @OptIn(FlowPreview::class)
    private suspend fun followChanges(onChanged: () -> Unit) {
        client.notifications.notifications
            .filter { it is Notification.MediaChanged }
            .debounce(CHANGE_DEBOUNCE)
            .collect { onChanged() }
    }
}
