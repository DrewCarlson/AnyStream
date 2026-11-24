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
package anystream.db

import anystream.models.MAX_CONTENT_AGE

/** Ratings that don't contain their age, by country. */
private val AGES_BY_COUNTRY: Map<String, Map<String, Int>> = mapOf(
    "US" to mapOf(
        "G" to 0,
        "PG" to 10,
        "R" to 17,
        "NC-17" to 18,
        "X" to 18,
        "TV-Y" to 0,
        "TV-G" to 0,
        "TV-PG" to 10,
        "TV-MA" to 17,
    ),
    "AU" to mapOf("P" to 0, "C" to 0, "G" to 0, "PG" to 10, "M" to 15),
    "BR" to mapOf("L" to 0, "LIVRE" to 0),
    "CA" to mapOf("G" to 0, "C" to 0, "PG" to 10, "R" to 18, "A" to 18),
    "DK" to mapOf("A" to 0),
    "ES" to mapOf("A" to 0, "AI" to 0, "TP" to 0, "APTA" to 0, "X" to 18),
    "FI" to mapOf("S" to 0),
    "FR" to mapOf("U" to 0, "TP" to 0, "TOUS PUBLICS" to 0),
    "GB" to mapOf("U" to 0, "UC" to 0, "PG" to 8),
    "IE" to mapOf("G" to 0, "PG" to 8),
    "IN" to mapOf("U" to 0, "UA" to 12, "U/A" to 12, "A" to 18, "S" to 18),
    "IT" to mapOf("T" to 0),
    "JP" to mapOf("G" to 0),
    "KR" to mapOf("ALL" to 0, "RESTRICTED SCREENING" to 18),
    "MX" to mapOf("AA" to 0, "A" to 0, "B" to 12, "C" to 18, "D" to 18),
    "NL" to mapOf("AL" to 0),
    "NO" to mapOf("A" to 0),
    "NZ" to mapOf("G" to 0, "PG" to 10, "M" to 16, "R" to 18),
    "SE" to mapOf("BTL" to 0),
    "SG" to mapOf("G" to 0, "PG" to 10),
)

private val AGE = Regex("\\d+")

/**
 * The youngest age that a title with the [rating] is suitable for, null when that isn't known.
 *
 * @param country that rated it. Without one it is most likely the US, and otherwise the strictest that uses the rating.
 */
fun findMinimumAge(
    rating: String?,
    country: String?,
): Int? {
    val name = rating?.trim()?.uppercase() ?: return null
    val age = if (country == null) {
        AGES_BY_COUNTRY.getValue("US")[name] ?: AGES_BY_COUNTRY.values.mapNotNull { it[name] }.maxOrNull()
    } else {
        AGES_BY_COUNTRY[country.uppercase()]?.get(name)
    }
    // Most ratings are ages, like "FSK 16", "12A" or "TV-14".
    return age ?: AGE
        .findAll(name)
        .mapNotNull { it.value.toIntOrNull() }
        .maxOrNull()
        ?.takeIf { it <= MAX_CONTENT_AGE }
}
