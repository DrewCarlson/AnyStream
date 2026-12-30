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
package anystream.presentation.media

import anystream.models.label
import anystream.models.seasonLabel
import anystream.presentation.season
import io.kotest.core.spec.style.FunSpec
import io.kotest.inspectors.forAll
import io.kotest.matchers.shouldBe

private const val BLOOD_WAR = "Thousand-Year Blood War"

class SeasonLabelTest :
    FunSpec({
        test("the number is added to a name without it") {
            seasonLabel(17, BLOOD_WAR) shouldBe "Season 17 · $BLOOD_WAR"
            seasonLabel(17, " $BLOOD_WAR ") shouldBe "Season 17 · $BLOOD_WAR"
            seasonLabel(2, "千年血戦篇") shouldBe "Season 2 · 千年血戦篇"
            season(17, BLOOD_WAR).label shouldBe "Season 17 · $BLOOD_WAR"
        }

        test("a name that tells the number stays as it is") {
            listOf(
                "Season 2",
                "season 02",
                "SEASON 2",
                "Series 2",
                "Staffel 2",
                "2",
                "02",
                "S2",
                "S02",
                "Season\u00A02",
                "Season #2",
                "Season 2: Book Two",
                "Season 2 - Asylum",
                "Asylum (Season 2)",
                "Book 2",
                "2nd Season",
                "2. Staffel",
                "2ª Temporada",
                "Season Two",
                "Series two: Asylum",
                "シーズン2",
                "第2期",
                "Сезон 2",
                "2 сезон",
                "2. série",
                "2. évad",
                "第二期",
                "第二季",
                "2期",
                "2기",
                "第２期",
                "シーズン２",
                "The Second Season",
            ).forAll { seasonLabel(2, it) shouldBe it }
            seasonLabel(2024, "Season 2024") shouldBe "Season 2024"
        }

        test("other numbers don't count") {
            seasonLabel(3, "Class of 1984") shouldBe "Season 3 · Class of 1984"
            listOf(
                "Season 12",
                "Season 21",
                "Season 1",
                "Part 20",
                "Top 2,000",
                "Version 2.5",
                "12",
                "2 Fast",
                "Book Two",
                "Season Twofold",
                "第十二期",
                "12期",
                "Season 1 Part 2",
            ).forAll { seasonLabel(2, it) shouldBe "Season 2 · $it" }
            seasonLabel(4, "The Final Season Part 2") shouldBe "Season 4 · The Final Season Part 2"
            seasonLabel(1984, "Class of 1984") shouldBe "Class of 1984"
        }

        test("a season without a name has its number") {
            listOf(null, "", "  ").forAll {
                seasonLabel(3, it) shouldBe "Season 3"
                seasonLabel(0, it) shouldBe "Specials"
            }
        }

        test("specials never have a number") {
            listOf("Specials", "Season 0", "OVAs", "Extras 2").forAll { seasonLabel(0, it) shouldBe it }
        }
    })
