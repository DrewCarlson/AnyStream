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
package anystream.util

import kotlin.js.Date
import kotlin.js.dateLocaleOptions
import kotlin.time.Duration
import kotlin.time.Instant

/** Release and air dates are stored without a time zone, "5 Jan 2026" in the language of the browser. */
fun Instant.formatReleaseDate(): String =
    Date(toEpochMilliseconds()).toLocaleDateString(
        emptyArray<String>(),
        dateLocaleOptions {
            day = "numeric"
            month = "short"
            year = "numeric"
            timeZone = "UTC"
        },
    )

/** The time of day after [duration], like "22:41". */
fun clockTimeAfter(duration: Duration): String =
    Date(Date.now() + duration.inWholeMilliseconds).toLocaleTimeString(
        emptyArray<String>(),
        dateLocaleOptions {
            hour = "numeric"
            minute = "2-digit"
        },
    )
