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

import anystream.client.findNumberStyle
import anystream.models.api.SettingField
import anystream.models.api.SettingFieldType
import anystream.models.api.check
import anystream.models.api.parseSettingNumber
import anystream.models.api.textOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The browser knows how numbers are written, and has other rules for regular expressions and characters than the JVM. */
class NumberStyleTest {
    @Test
    fun writesAndReadsNumbersOfTheLanguage() {
        val written = mapOf("en-US" to "1,234.5", "de-DE" to "1.234,5", "fr-FR" to "1\u202F234,5")
        written.forEach { (language, text) ->
            val style = findNumberStyle(language)
            assertEquals(text, style.format(1234.5), language)
            assertEquals(1234.5, style.parse(text), language)
            assertEquals(2.5, style.parse("2,5"), language)
            assertEquals(0.5, style.parse(".5"), language)
        }
        // Browsers don't agree which of the two apostrophes it is.
        listOf("1'234.5", "1\u2019234.5").forEach { assertEquals(1234.5, findNumberStyle("de-CH").parse(it)) }
        listOf("ar-EG", "fa-IR").map(::findNumberStyle).forEach {
            assertEquals(0.5, it.parse(it.formatInput(0.5)))
            assertEquals(1234.5, it.parse(it.format(1234.5)))
        }
        assertEquals(1000.0, findNumberStyle("de-DE").parse("1.000"))
        assertEquals(1.0, findNumberStyle("en-US").parse("1.000"))
        // Spain only separates from five digits on.
        assertEquals(12_345.5, findNumberStyle("es-ES").parse("12.345,5"))
        assertEquals(1.5, findNumberStyle().parse("1.5"))
    }

    @Test
    fun checksAndDescribesLikeTheServer() {
        assertEquals(2.5, parseSettingNumber(" 2,5 "))
        assertNull(parseSettingNumber("1,000"))
        assertNull(parseSettingNumber("1e3"))
        val storage = SettingField("a", SettingFieldType.NUMBER, "Storage", min = "1", max = "1000000", unit = "GB")
        assertEquals("1,000,000 GB", storage.textOf(listOf("1000000")))
        assertEquals("Enter 1 to 1,000,000 GB.", storage.check(listOf("0.5")).problem)
        assertEquals("2.5", storage.check(listOf("2.50")).value)
        val hours = SettingField("b", SettingFieldType.TIME_RANGE, "Hours")
        assertEquals("22:00 to 06:00", hours.textOf(listOf("22:00-06:00")))
        assertNull(hours.check(listOf("22:00-06:00")).problem)
    }
}
