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
package anystream.presentation.stats

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.api.PersonalStats
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock

data class StatsScreenProps(
    val lastLoaded: LastLoaded = LastLoaded(),
    /** Browsers don't tell the name with the rest of the time zone. */
    val zoneId: String = TimeZoneContext.System.currentTimeZone().id,
)

@SingleIn(AppScope::class)
@Inject
class StatsScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<StatsScreenProps, StatsScreenModel> {
    private class Content(
        val year: Int?,
        val stats: PersonalStats,
    )

    @Composable
    override fun model(props: StatsScreenProps): StatsScreenModel {
        var content by remember { mutableStateOf(props.lastLoaded.content as? Content) }
        var year by remember { mutableStateOf(content?.year) }
        var loads by remember { mutableIntStateOf(0) }
        var hasFailed by remember { mutableStateOf(false) }

        LaunchedEffect(year, loads) {
            hasFailed = false
            val selected = year
            val today = Clock.System
                .now()
                .toLocalDateTime(TimeZoneContext.System.currentTimeZone())
                .date
            val (from, to) = statsPeriod(selected, today)
            try {
                content = Content(selected, client.user.getStats(from, to, props.zoneId))
                props.lastLoaded.content = content
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                hasFailed = true
            }
        }

        return StatsScreenModel(
            year = year,
            years = (content?.stats?.years.orEmpty() + listOfNotNull(year)).distinct().sortedDescending(),
            // The numbers of another period would be wrong.
            stats = content?.takeIf { it.year == year }?.stats,
            hasFailed = hasFailed,
            onSelectYear = { year = it },
            onRetry = { loads += 1 },
        )
    }
}
