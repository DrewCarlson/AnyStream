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

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class ContentRatingsTest :
    FunSpec({
        test("the age of a rating depends on its country") {
            listOf(
                Triple("G", "US", 0),
                Triple("PG", "US", 10),
                Triple("PG-13", "US", 13),
                Triple("R", "US", 17),
                Triple("NC-17", "US", 18),
                Triple("TV-Y", "US", 0),
                Triple("TV-Y7", "US", 7),
                Triple("TV-Y7-FV", "US", 7),
                Triple("TV-14", "US", 14),
                Triple("TV-MA", "US", 17),
                Triple("NR", "US", null),
                Triple("Not Rated", "US", null),
                Triple("", "US", null),
                Triple(null, "US", null),
                Triple("FSK 0", "DE", 0),
                Triple("16", "DE", 16),
                Triple("PG", "GB", 8),
                Triple("12A", "GB", 12),
                Triple("R18", "GB", 18),
                Triple("Tous publics", "FR", 0),
                Triple("-12", "FR", 12),
                Triple("A", "ES", 0),
                Triple("A", "IN", 18),
                Triple("UA 16+", "IN", 16),
                Triple("MA15+", "AU", 15),
                Triple("R18+", "AU", 18),
                Triple("VM14", "IT", 14),
                Triple("L", "BR", 0),
                Triple("R15+", "JP", 15),
                Triple("14A", "CA", 14),
                Triple("unknown", "FR", null),
                Triple("1995", "FR", null),
                // From before the country was stored.
                Triple("PG", null, 10),
                Triple("tv-ma", null, 17),
                Triple("A", null, 18),
                Triple("16", null, 16),
                Triple("Unrated", null, null),
            ).forEach { (rating, country, age) ->
                Triple(rating, country, findMinimumAge(rating, country)) shouldBe
                    Triple(rating, country, age)
            }
        }
    })
