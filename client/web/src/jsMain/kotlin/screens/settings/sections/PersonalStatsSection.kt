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
package anystream.screens.settings.sections

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import anystream.LocalAnyStreamClient
import anystream.components.CardLink
import anystream.models.api.PersonalStats
import anystream.presentation.stats.StatsRow
import anystream.presentation.stats.StatsScreenModel
import anystream.presentation.stats.StatsScreenPresenter
import anystream.presentation.stats.StatsScreenProps
import anystream.presentation.stats.facts
import anystream.presentation.stats.sections
import anystream.presentation.stats.toSentence
import anystream.screens.settings.SettingsSection
import anystream.screens.settings.SettingsStatGrid
import anystream.screens.settings.SettingsSubheading
import anystream.screens.settings.StatCardData
import org.jetbrains.compose.web.attributes.selected
import org.jetbrains.compose.web.css.percent
import org.jetbrains.compose.web.css.width
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Option
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Select
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul
import kotlin.time.Duration

/** What the user who is signed in watched in a year or lately. */
@Composable
fun PersonalStatsSection() {
    val client = LocalAnyStreamClient.current
    val presenter = remember(client) { StatsScreenPresenter(client) }
    val model = presenter.model(remember { StatsScreenProps(zoneId = browserZoneId()) })
    val stats = model.stats
    SettingsSection(title = "Statistics", subtitle = "What you watched, from your history. Only you can see this page.") {
        PeriodSelect(model)
        when {
            stats == null && model.hasFailed -> {
                FormMessage("Your statistics couldn't be loaded.", isError = true)
                SettingsButton("Try again", onClick = model.onRetry)
            }

            stats == null -> {
                P { Text("Loading…") }
            }

            stats.watched == Duration.ZERO -> {
                P { Text("You watched nothing in this time.") }
            }

            else -> {
                Statistics(model.year, stats)
            }
        }
    }
}

@Composable
private fun PeriodSelect(model: StatsScreenModel) {
    Select({
        classes("form-select", "w-auto", "mb-3")
        attr("aria-label", "Period")
        onChange { event -> model.onSelectYear(event.value?.toIntOrNull()) }
    }) {
        model.periods.forEach { (year, name) ->
            key(year) { Option(year?.toString().orEmpty(), { if (year == model.year) selected() }) { Text(name) } }
        }
    }
}

@Composable
private fun Statistics(
    year: Int?,
    stats: PersonalStats,
) {
    P({ classes("text-secondary", "mb-0") }) { Text("You watched") }
    P({ classes("fs-3", "fw-bold") }) { Text(stats.watched.toSentence()) }
    SettingsStatGrid(stats.facts.map { StatCardData(it.label, it.value, it.detail) })
    val sections = remember(year, stats) { stats.sections(year) }
    sections.forEach { section ->
        key(section.title) {
            SettingsSubheading(section.title)
            Ul({ classes("list-unstyled", "mb-3") }) { section.rows.forEach { SectionRow(it) } }
        }
    }
}

@Composable
private fun SectionRow(row: StatsRow) {
    Li({ classes("as-stats-row") }) {
        val id = row.metadataId
        Div({ classes("as-stats-label") }) {
            if (id == null) Text(row.label) else CardLink("/media/${id.value}", {}) { Text(row.label) }
        }
        Div({ if (row.share != null) classes("as-stats-bar") }) {
            row.share?.let { share -> Div({ style { width((share * 100).percent) } }) }
        }
        Span({ classes("as-stats-value", "text-secondary") }) { Text(row.value) }
    }
}

/** The time zone of the system has no name in browsers. */
internal fun browserZoneId(): String = js("Intl.DateTimeFormat().resolvedOptions().timeZone").unsafeCast<String?>() ?: "UTC"
