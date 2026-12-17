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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.ErrorBar
import anystream.models.Permission
import anystream.models.api.PlaybackStats
import anystream.models.asFriendlyString
import anystream.presentation.media.toDateString
import anystream.screens.settings.SettingsSection
import anystream.screens.settings.SettingsStatGrid
import anystream.screens.settings.StatCardData
import kotlinx.coroutines.CancellationException
import org.jetbrains.compose.web.attributes.Scope
import org.jetbrains.compose.web.attributes.scope
import org.jetbrains.compose.web.attributes.selected
import org.jetbrains.compose.web.dom.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

private val PERIODS = listOf(7 to "Last 7 days", 30 to "Last 30 days", 90 to "Last 90 days", 365 to "Last year")

@Composable
fun PlaybackStatisticsSection() {
    SettingsSection("Activity and history", "What everybody watches on this server.") { PlaybackStatistics() }
}

/** How much all users watch, only for administrators. */
@Composable
internal fun PlaybackStatistics() {
    val client = LocalAnyStreamClient.current
    val permissions by remember { client.user.permissions }.collectAsState(null)
    if (!Permission.check(Permission.ConfigureSystem, permissions.orEmpty())) return

    var days by remember { mutableIntStateOf(30) }
    var loads by remember { mutableIntStateOf(0) }
    var stats by remember { mutableStateOf<PlaybackStats?>(null) }
    var hasFailed by remember { mutableStateOf(false) }
    LaunchedEffect(days, loads) {
        hasFailed = false
        try {
            stats = client.admin.getPlaybackStats(days)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Those of another time would be wrong.
            stats = null
            hasFailed = true
        }
    }

    Select({
        classes("form-select", "w-auto", "mb-3")
        attr("aria-label", "Time of the statistics")
        onChange { event -> event.value?.toIntOrNull()?.let { days = it } }
    }) {
        PERIODS.forEach { (value, name) -> Option("$value", { if (value == days) selected() }) { Text(name) } }
    }
    val current = stats
    when {
        hasFailed -> {
            ErrorBar("The statistics could not be loaded.") { loads += 1 }
        }

        current == null -> {
            LoadingText()
        }

        current.plays == 0 -> {
            P { Text("Nobody watched anything in this time.") }
        }

        else -> {
            StatisticsTables(current)
        }
    }
}

@Composable
private fun StatisticsTables(stats: PlaybackStats) {
    SettingsStatGrid(
        listOf(
            StatCardData("Watched", stats.watched.label, plays(stats.plays)),
            StatCardData("Viewers", "${stats.users.size}", ""),
        ),
    )
    StatisticsTable(
        columns = listOf("User", "Watched", "Plays", "Last played"),
        rows = stats.users.map {
            listOf(it.user.displayName.ifBlank { it.user.username }, it.watched.label, "${it.plays}", it.lastPlayedAt.toDateString())
        },
    )
    StatisticsTable(
        columns = listOf("Most watched", "Watched", "Plays", "Users"),
        rows = stats.titles.map {
            listOf(it.title.ifEmpty { "Unknown title" }, it.watched.label, "${it.plays}", "${it.users}")
        },
    )
}

@Composable
private fun StatisticsTable(
    columns: List<String>,
    rows: List<List<String>>,
) {
    Div({ classes("table-responsive") }) {
        Table({ classes("table") }) {
            Thead { Tr { columns.forEach { Th({ scope(Scope.Col) }) { Text(it) } } } }
            Tbody { rows.forEach { row -> Tr { row.forEach { Td { Text(it) } } } } }
        }
    }
}

private fun plays(count: Int): String = if (count == 1) "1 play" else "$count plays"

private val Duration.label: String get() = if (this < 1.minutes) "0 min" else asFriendlyString()
