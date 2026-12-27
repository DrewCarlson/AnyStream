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
package anystream.client

import anystream.models.api.NumberStyle
import anystream.models.api.SettingField
import anystream.models.api.SettingFieldType
import anystream.models.api.check
import anystream.models.api.rangeText
import anystream.models.api.textOf
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.util.Locale

class LanguageTest :
    FunSpec({
        val german = NumberStyle(',', '.')
        val french = NumberStyle(',', '\u202F')
        val swiss = NumberStyle('.', '\u2019')
        val arabic = NumberStyle('\u066B', '\u066C')

        fun check(
            style: NumberStyle,
            vararg numbers: Pair<String, Double?>,
        ) = numbers.forEach { (text, number) -> (text to style.parse(text)) shouldBe (text to number) }

        test("a point and a comma are decimals in each language") {
            listOf(NumberStyle.English, german, french, swiss, arabic, NumberStyle('.', null)).forEach { style ->
                check(
                    style,
                    "2" to 2.0,
                    " 2.5 " to 2.5,
                    "2,5" to 2.5,
                    ".5" to 0.5,
                    ",5" to 0.5,
                    "0,500" to 0.5,
                    "0.500" to 0.5,
                    "2." to 2.0,
                    "-1,5" to -1.5,
                    "1 000" to 1000.0,
                    "" to null,
                    "." to null,
                    "-" to null,
                    "1.2.3" to null,
                    "1e3" to null,
                    "NaN" to null,
                    "5 GB" to null,
                    "1 0 0" to null,
                    "9999999999999" to null,
                )
            }
        }

        test("thousands are read as they are written in the language") {
            check(NumberStyle.English, "1,000" to 1000.0, "1.000" to 1.0, "1,000,000.5" to 1_000_000.5, "1.000,5" to null, "10,00" to 10.0)
            check(german, "1.000" to 1000.0, "1,000" to 1.0, "1.000.000,5" to 1_000_000.5, "1,000.5" to null, "10.00" to 10.0)
            check(french, "1\u202F000,5" to 1000.5, "1\u00A0000" to 1000.0, "1 00" to null)
            check(swiss, "1\u2019000.5" to 1000.5, "1'000" to 1000.0)
        }

        test("digits of other scripts are read") {
            check(NumberStyle.English, "\u0662\u066B\u0665" to 2.5, "\u0661\u066C\u0660\u0660\u0660" to 1000.0)
            check(arabic, "\u0660\u066B\u0665" to 0.5, "1\u066C000\u066B5" to 1000.5, "1\u066B5\u066B5" to null)
        }

        test("numbers are written as in the language") {
            fun NumberStyle.write(number: Double) = format(number) to formatInput(number)
            NumberStyle.English.write(1_234_567.5) shouldBe ("1,234,567.5" to "1234567.5")
            german.write(1_234_567.5) shouldBe ("1.234.567,5" to "1234567,5")
            german.write(-1000.0) shouldBe ("-1.000" to "-1000")
            french.write(100.0) shouldBe ("100" to "100")
            NumberStyle(',', ',').write(1000.5) shouldBe ("1000,5" to "1000,5")
        }

        test("what is written in a field can be read again") {
            listOf(NumberStyle.English, german, french, swiss, arabic).forEach { style ->
                listOf(0.0, 0.125, 1.5, 999.999, 1000.0, 1_000_000.0).forEach {
                    style.parse(style.formatInput(it)) shouldBe it
                    style.parse(style.format(it)) shouldBe it
                }
            }
        }

        test("texts and problems have the numbers of the language") {
            val storage = SettingField("a", SettingFieldType.NUMBER, "Storage", min = "0.5", max = "1000000", unit = "GB")
            storage.rangeText(german) shouldBe "0,5 to 1.000.000 GB"
            storage.textOf(listOf("2500.5"), numbers = german) shouldBe "2.500,5 GB"
            storage.check(listOf("0.1"), german).problem shouldBe "Enter 0,5 to 1.000.000 GB."
            // A value with a point is one that is sent, in every language.
            storage.check(listOf("1.125"), german).value shouldBe "1.125"
        }

        test("the language of the device decides") {
            val before = Locale.getDefault()
            try {
                Locale.setDefault(Locale.GERMANY)
                findNumberStyle().format(1234.5) shouldBe "1.234,5"
                findLanguage() shouldBe "de-DE"
                Locale.setDefault(Locale.US)
                findNumberStyle().format(1234.5) shouldBe "1,234.5"
            } finally {
                Locale.setDefault(before)
            }
        }
    })
