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
package anystream.client.api

import anystream.models.api.CALENDAR_DAYS_MAX
import anystream.models.api.CalendarKind
import anystream.models.api.CalendarResponse
import anystream.models.api.CalendarScope
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.plus

/** When movies and episodes come out. */
class CalendarApiClient(
    private val core: AnyStreamApiCore,
) {
    /** Everything from [from] until [to], both included. Periods with too many entries for one answer are divided. */
    suspend fun get(
        from: LocalDate,
        to: LocalDate,
        scope: CalendarScope = CalendarScope.ALL,
        kinds: Set<CalendarKind> = CalendarKind.entries.toSet(),
    ): CalendarResponse {
        val days = from.daysUntil(to)
        if (days < CALENDAR_DAYS_MAX) {
            val response = request(from, to, scope, kinds)
            if (response.isComplete || days <= 0) return response
        }
        val middle = from.plus(days / 2, DateTimeUnit.DAY)
        val first = get(from, middle, scope, kinds)
        val second = get(middle.plus(1, DateTimeUnit.DAY), to, scope, kinds)
        return CalendarResponse(
            entries = first.entries + second.entries,
            nextDate = second.nextDate,
            previousDate = first.previousDate,
            isComplete = first.isComplete && second.isComplete,
        )
    }

    private suspend fun request(
        from: LocalDate,
        to: LocalDate,
        scope: CalendarScope,
        kinds: Set<CalendarKind>,
    ): CalendarResponse =
        core.http
            .get("/api/calendar") {
                parameter("from", from)
                parameter("to", to)
                parameter("scope", scope.name.lowercase())
                parameter("kinds", kinds.joinToString(",") { it.name.lowercase() })
            }.bodyOrThrow()
}
