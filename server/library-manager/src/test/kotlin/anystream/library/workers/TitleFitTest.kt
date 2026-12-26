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
package anystream.library.workers

import anystream.media.file.ReleaseName
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class TitleFitTest :
    FunSpec({
        fun fit(
            name: String,
            nameYear: Int?,
            title: String,
            year: Int?,
            vararg otherTitles: String,
        ) = listOf(ReleaseName(name, nameYear)).fitOf(title, year, otherTitles.toList())

        test("a file can have the name of a title in another country") {
            fit("47 Samurai", 1962, "Chûshingura", 1962) shouldBe TitleFit.UNCERTAIN
            fit("47 Samurai", 1962, "Chûshingura", 1962, "47 Ronin", "47 Samurai") shouldBe TitleFit.SAME
            fit("47 Samurai", 1962, "Chûshingura", 1980, "47 Samurai") shouldBe TitleFit.UNCERTAIN
            // Part of another name says little.
            fit("47", 1962, "Chûshingura", 1962, "47 Samurai") shouldBe TitleFit.UNCERTAIN
        }

        test("spelling differences don't matter") {
            fit("Chushingura", 1962, "Chûshingura", 1962) shouldBe TitleFit.SAME
            fit("Amelie", 2001, "Amélie", 2001) shouldBe TitleFit.SAME
            fit("Fast and Furious", 2009, "Fast & Furious", 2009) shouldBe TitleFit.SAME
            fit("Angels Demons", 2009, "Angels & Demons", 2009) shouldBe TitleFit.SAME
            fit("Andor", 2022, "Or", 2022) shouldBe TitleFit.PARTIAL
        }
    })
