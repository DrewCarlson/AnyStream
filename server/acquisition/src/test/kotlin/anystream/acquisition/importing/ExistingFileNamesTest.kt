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
package anystream.acquisition.importing

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class ExistingFileNamesTest :
    FunSpec({
        test("search alternatives keep original evidence and do not change the source") {
            val name = "[fox] Arrival Arrival (2016)"
            val results = suggestSearches(name, null)
            results.first().query shouldBe "Arrival (2016)"
            results.last().query shouldBe name
            suggestSearches("1917", null).single().query shouldBe "1917"
            suggestSearches("[REC] (2007)", null).single().query shouldBe "[REC] (2007)"
            suggestSearches("S01E01-E02", "The Show").first().query shouldBe "The Show"
        }

        test("a corrected title retains release details and avoids a conflicting year") {
            correctTitle("Alen.1979.1080p-GRP", "Alien", 1979) shouldBe "Alien.1979.1080p-GRP"
            correctTitle("[fox] Severence.S01E01-E02", "Severance", 2022) shouldBe "[fox] Severance.S01E01-E02"
            correctTitle("Alen", "Alien", 1979) shouldBe "Alien"
            correctTitle("S01E01", "Severance", 2022) shouldBe "Severance - S01E01"
            correctEpisodeTitle("Severance - S01E01 - Old [HD]", "New") shouldBe "Severance - S01E01 - New [HD]"
            correctTitle("Alien.1980", "Alien", 1979) shouldBe null
            correctTitle("Wonder Woman 1984", "Wonder Woman 1984", 2020) shouldBe null
        }
    })
