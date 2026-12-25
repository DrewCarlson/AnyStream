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
package anystream.util

import anystream.models.MetadataId
import anystream.routing.Routes
import io.ktor.http.parseQueryString
import kotlinx.browser.window
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

private const val TIME_PARAMETER = "t"

/** The page of a title that offers to play it from [position]. */
internal fun momentLink(
    id: MetadataId,
    position: Duration,
): String = "${window.location.origin}/${Routes.Details(id).path}?$TIME_PARAMETER=${position.inWholeSeconds}"

/** Where the query of an address wants to start, null for anything unexpected because everybody can write one. */
internal fun parseMoment(query: String): Duration? =
    parseQueryString(query.removePrefix("?"))[TIME_PARAMETER]
        ?.toIntOrNull()
        ?.seconds
        ?.takeIf { it.isPositive() && it < 1.days }
