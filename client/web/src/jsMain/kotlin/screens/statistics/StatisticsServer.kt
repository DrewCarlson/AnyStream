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
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import anystream.components.Avatar
import anystream.components.CardLink
import anystream.components.EmptyAction
import anystream.components.EmptyState
import anystream.components.activity.BiIcon
import anystream.models.api.StatsAmount
import anystream.models.api.StatsMeasure
import anystream.models.api.StatsPerson
import anystream.models.api.StatsUnwatchedTitle
import anystream.presentation.statistics.StatsAction
import anystream.presentation.statistics.StatsContent
import anystream.presentation.statistics.StatsFilter
import anystream.presentation.statistics.StatsPageModel
import anystream.presentation.statistics.StatsRange
import anystream.presentation.statistics.StatsText
import anystream.presentation.statistics.detailsSinceText
import anystream.presentation.statistics.deviceBars
import anystream.presentation.statistics.hasDetails
import anystream.presentation.statistics.methodBars
import anystream.presentation.statistics.networkBars
import anystream.presentation.statistics.neverWatchedText
import anystream.presentation.statistics.ofShares
import anystream.presentation.statistics.peakChart
import anystream.presentation.statistics.peakTable
import anystream.presentation.statistics.peakText
import anystream.presentation.statistics.playedShare
import anystream.presentation.statistics.playedText
import anystream.presentation.statistics.reasonBars
import anystream.presentation.statistics.table
import anystream.presentation.statistics.text
import anystream.presentation.statistics.toPercent
import anystream.presentation.statistics.toShortDayText
import anystream.presentation.statistics.toStorage
import anystream.presentation.statistics.toText
import anystream.presentation.statistics.value
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.css.height
import org.jetbrains.compose.web.css.percent
import org.jetbrains.compose.web.css.width
import org.jetbrains.compose.web.dom.B
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.I
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Small
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul
import kotlin.time.Duration
import kotlin.time.Instant

private val Instant.day: LocalDate get() = toLocalDateTime(TimeZoneContext.System.currentTimeZone()).date

@Composable
internal fun StatsPeoplePage(
    model: StatsPageModel,
    content: StatsContent.People,
) {
    val people = content.people
    val measure = content.place.filter.measure
    if (people.total == StatsAmount()) {
        NothingFits(model)
        return
    }
    val most = people.people.maxOf { it.amount.value(measure) }
    StatsCard("people", "People", isWide = true, table = { people.table(measure) }) {
        Ul({ classes("as-stats-people") }) {
            people.people.forEach { person ->
                key(person.user.id) {
                    Li { PersonRow(person, measure, if (most > 0) person.amount.value(measure) / most else 0.0, model) }
                }
            }
        }
    }
}

@Composable
private fun PersonRow(
    person: StatsPerson,
    measure: StatsMeasure,
    size: Double,
    model: StatsPageModel,
) {
    Button({
        type(ButtonType.Button)
        attr(KEY, "user-${person.user.id.value}")
        onClick { model.onAction(StatsAction.OpenUser(person.user)) }
    }) {
        Avatar(person.user.displayName, 36, person.user.avatarColor)
        Span({ classes("as-stats-item-text") }) {
            B { Text(person.user.displayName) }
            person.device?.let { Small { Text("Mostly $it") } }
        }
        Span({ classes("as-stats-person-amount") }) {
            Span({ classes("as-stats-bar-track") }) { I({ style { width((size * 100).percent) } }) }
            Span { Text(person.amount.text(measure)) }
        }
        MonthsLine(person.months)
        Span({ classes("as-stats-item-value") }) {
            Small { Text("Last played") }
            Text(person.lastPlayedAt?.day?.toShortDayText(model.today) ?: "Never")
        }
        BiIcon("bi-chevron-right")
    }
}

/** The last two years, each row compared to itself. */
@Composable
private fun MonthsLine(months: List<Duration>) {
    val most = months.maxOrNull()?.takeIf { it > Duration.ZERO }
    Span({
        classes("as-stats-months-line")
        attr("aria-hidden", "true")
    }) {
        if (most != null) months.forEach { month -> I({ style { height((month / most * 100).percent) } }) }
    }
}

@Composable
internal fun StatsPlaybackPage(
    model: StatsPageModel,
    content: StatsContent.Playback,
    isNarrow: Boolean,
) {
    val playback = content.playback
    val filter = content.place.filter
    val measure = filter.measure
    if (playback.total == StatsAmount()) {
        NothingFits(model)
        return
    }
    val since = model.options?.detailsSince
    val start = filter.range.days(model.today)?.start ?: model.options?.first
    val isPartly = since != null && start != null && start < since
    if (playback.hasDetails &&
        isPartly
    ) {
        model.options?.detailsSinceText(isPartly = true, hasPeak = model.person == null)?.let { StatsNote(it) }
    }
    Div({ classes("as-stats-cards") }) {
        if (playback.peak > 0 && model.person == null) PeakCard(model, content, isNarrow)
        if (!playback.hasDetails) {
            Div({ classes("is-wide") }) { NotRecorded(model) }
            return@Div
        }
        val methods = remember(playback, measure) { playback.methodBars(measure) }
        val reasons = remember(playback, measure) { playback.reasonBars(measure) }
        val devices = remember(playback, measure) { playback.deviceBars(measure) }
        if (methods.isNotEmpty()) {
            StatsCard(
                cardId = "methods",
                title = StatsText.HOW_IT_WAS_PLAYED,
                isWide = reasons.isEmpty(),
                table = { methods.table("Playback", measure.ofShares) },
            ) {
                StatsMethods(methods) { model.onAction(StatsAction.OpenHistory(filter.copy(method = it))) }
                Networks(content, model)
            }
        }
        if (reasons.isNotEmpty()) {
            StatsCard("reasons", StatsText.WHY_TRANSCODED, isWide = methods.isEmpty(), table = { reasons.table("Reason", measure) }) {
                Div({ classes("is-transcoding") }) {
                    StatsBars(reasons, "reasons") { model.onAction(StatsAction.OpenHistory(filter.copy(reason = it))) }
                }
            }
        }
        if (devices.isNotEmpty()) {
            StatsCard("devices", StatsText.DEVICES, isWide = true, table = { devices.table("Device", measure) }) {
                StatsBars(devices, "devices", leading = { BiIcon(deviceIcon(it)) }) { device ->
                    model.onAction(StatsAction.OpenHistory(filter.copy(device = device)))
                }
            }
        }
    }
}

private fun deviceIcon(name: String): String =
    when {
        "TV" in name || "Chromecast" in name -> "bi-tv"
        "iPad" in name || "tablet" in name.lowercase() -> "bi-tablet"
        "iPhone" in name || "phone" in name.lowercase() || "Pixel" in name || "Galaxy S" in name -> "bi-phone"
        else -> "bi-display"
    }

@Composable
private fun PeakCard(
    model: StatsPageModel,
    content: StatsContent.Playback,
    isNarrow: Boolean,
) {
    val playback = content.playback
    val chart = remember(playback, isNarrow, model.today) { playback.peakChart(isNarrow, model.today, content.place.filter.range) }
    StatsCard("peak", StatsText.AT_THE_SAME_TIME, isWide = true, table = { chart.peakTable() }) {
        playback.peakText()?.let { text ->
            P({ classes("as-stats-sentence") }) {
                val date = playback.peakDate
                if (date == null) {
                    Text(text)
                } else {
                    Button({
                        classes("as-stats-text-link")
                        type(ButtonType.Button)
                        attr(KEY, "peak-day")
                        onClick { model.onAction(StatsAction.OpenRange(StatsRange.Day(date))) }
                    }) { Text(text) }
                }
            }
        }
        if (chart.columns.size > 1) {
            StatsColumns(chart, "peak", StatsText.AT_THE_SAME_TIME, model.today, isLow = true) { model.onAction(StatsAction.OpenRange(it)) }
        }
    }
}

@Composable
private fun Networks(
    content: StatsContent.Playback,
    model: StatsPageModel,
) {
    val filter = content.place.filter
    val networks = remember(content.playback, filter.measure) { content.playback.networkBars(filter.measure) }
    if (networks.isEmpty()) return
    Div({ classes("as-stats-networks") }) {
        networks.forEach { network ->
            key(network.key) {
                Button({
                    type(ButtonType.Button)
                    attr(KEY, "network-${network.key}")
                    onClick { model.onAction(StatsAction.OpenHistory(filter.copy(isRemote = network.key))) }
                }) {
                    BiIcon(if (network.key) "bi-globe2" else "bi-house")
                    Span {
                        B { Text(network.share.toPercent()) }
                        Small { Text(network.label) }
                    }
                }
            }
        }
    }
}

@Composable
private fun NotRecorded(model: StatsPageModel) {
    val since = model.options?.detailsSince
    EmptyState(
        icon = "bi-activity",
        title = StatsText.NOT_RECORDED,
        body = model.options?.detailsSinceText(isPartly = false),
        action = since?.let { date ->
            EmptyAction(StatsText.SHOW_SINCE_THEN) { model.onAction(StatsAction.SetRange(StatsRange.of(date, model.today))) }
        },
    )
}

@Composable
internal fun StatsLibraryPage(
    model: StatsPageModel,
    content: StatsContent.Library,
) {
    val filter = content.place.filter
    Div({ classes("as-stats-cards") }) {
        if (content.libraries.isNotEmpty()) {
            StatsCard("libraries", StatsText.LIBRARIES, isWide = true) { Libraries(model, content, filter) }
        }
        val hasUnwatched = content.neverWatchedCount > 0
        StatsCard(
            cardId = "never-watched",
            title = StatsText.NEVER_WATCHED,
            isWide = true,
            detail = if (hasUnwatched) neverWatchedText(content.neverWatchedCount, content.neverWatchedBytes) else null,
        ) {
            if (hasUnwatched) {
                Ul({ classes("as-stats-list") }) { content.neverWatched.forEach { key(it.title.id) { Li { UnwatchedTitle(it) } } } }
                ShowMore(content.paging, model.onAction)
            } else {
                P({ classes("as-stats-sentence") }) { Text(StatsText.ALL_WATCHED) }
            }
        }
    }
}

@Composable
private fun Libraries(
    model: StatsPageModel,
    content: StatsContent.Library,
    filter: StatsFilter,
) {
    Ul({ classes("as-stats-libraries") }) {
        content.libraries.forEach { library ->
            key(library.library.id) {
                Li {
                    Button({
                        type(ButtonType.Button)
                        attr(KEY, "library-${library.library.id.value}")
                        onClick { model.onAction(StatsAction.OpenTitles(filter.copy(kind = null, libraryId = library.library.id))) }
                    }) {
                        Span {
                            B { Text(library.library.name) }
                            Small { Text(library.amount.text(filter.measure)) }
                        }
                        Span({ classes("as-stats-bar-track") }) { I({ style { width((library.playedShare * 100).percent) } }) }
                        Small { Text(library.playedText) }
                    }
                }
            }
        }
    }
}

@Composable
private fun UnwatchedTitle(unwatched: StatsUnwatchedTitle) {
    val title = unwatched.title
    CardLink(title.url, { classes("as-stats-item") }) {
        StatsPoster(title.id, title.kind, title.title, title.exists)
        Span({ classes("as-stats-item-text") }) {
            B { Text(title.title) }
            Small { Text(listOfNotNull(title.year?.toString(), "Added ${unwatched.addedAt.day.toText()}").joinToString(" · ")) }
        }
        Span({ classes("as-stats-item-value") }) { Text(unwatched.sizeBytes.toStorage()) }
    }
}
