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
package anystream

import anystream.client.findFirstDayOfWeek
import kotlinx.datetime.DayOfWeek
import kotlin.test.Test
import kotlin.test.assertEquals

class FirstDayOfWeekTest {
    @Test
    fun weeksStartLikeInTheRegionOfTheLanguage() {
        val expected = mapOf(
            "en-US" to DayOfWeek.SUNDAY,
            "en-GB" to DayOfWeek.MONDAY,
            "de" to DayOfWeek.MONDAY,
            "ja" to DayOfWeek.SUNDAY,
            "ar-EG" to DayOfWeek.SATURDAY,
        )
        assertEquals(expected, expected.mapValues { (language) -> findFirstDayOfWeek(language) })
    }
}
