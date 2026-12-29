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
package anystream.service.requests

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import kotlin.time.Instant

class LatestSeasonTest :
    FunSpec({
        val today = LocalDate(2026, 12, 28)

        fun episode(
            season: Int,
            date: String?,
        ) = EpisodeDate(season, date?.let { Instant.parse(if ('T' in it) it else "${it}T00:00:00Z") })

        fun find(vararg episodes: EpisodeDate) = LatestSeason.find(episodes.toList(), today)

        test("the season that is running is the latest one, not the next one") {
            find(
                episode(1, "2024-01-01"),
                episode(2, "2026-12-20"),
                episode(2, "2027-01-03"),
                episode(3, "2027-10-01"),
                episode(3, null),
            ) shouldBe 2
        }

        test("the order of the episodes doesn't matter") {
            find(episode(3, "2025-01-01"), episode(1, "2026-12-01"), episode(2, "2024-01-01")) shouldBe 3
        }

        test("an episode that airs today is out for the whole day in UTC") {
            find(episode(1, "2025-01-01"), episode(2, "2026-12-28")) shouldBe 2
            find(episode(1, "2025-01-01"), episode(2, "2026-12-28T23:59:59Z")) shouldBe 2
            find(episode(1, "2025-01-01"), episode(2, "2026-12-29")) shouldBe 1
        }

        test("a show that hasn't started begins with its first season") {
            find(episode(2, "2028-01-01"), episode(1, "2027-01-01")) shouldBe 1
        }

        test("seasons without dates only count when nothing else is known") {
            find(episode(1, null), episode(2, null)) shouldBe 1
            find(episode(1, "2020-01-01"), episode(2, null)) shouldBe 1
        }

        test("specials are no season") {
            find(episode(0, "2026-01-01")).shouldBeNull()
            find(episode(0, "2026-01-01"), episode(1, "2027-01-01")) shouldBe 1
            find().shouldBeNull()
        }
    })
