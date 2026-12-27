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
package anystream.presentation

import anystream.models.api.MINUTES_PER_DAY
import anystream.models.api.ViewingDay
import anystream.presentation.profile.fromOptions
import anystream.presentation.profile.maxMinutesOptions
import anystream.presentation.profile.untilOptions
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class ViewingDaysTest :
    FunSpec({
        test("what can be chosen fits together") {
            val day = ViewingDay(maxMinutes = 50, fromMinute = 8 * 60, untilMinute = 20 * 60)
            day.label shouldBe "50 min, 8:00 to 20:00"
            ViewingDay().label shouldBe "No limit"
            day.maxMinutesOptions.count { it.first == 50 } shouldBe 1
            day.fromOptions.run { first() to last() } shouldBe ((0 to "0:00") to (23 * 60 + 30 to "23:30"))
            day.untilOptions.run { first() to last() } shouldBe ((8 * 60 + 30 to "8:30") to (MINUTES_PER_DAY to "24:00"))
        }
    })
