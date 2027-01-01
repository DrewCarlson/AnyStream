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
package anystream.presentation.server

import anystream.models.ProviderProblem
import anystream.models.QualityProfileId
import anystream.models.Refusal
import anystream.models.RefusalReason
import anystream.models.SearchCategory
import anystream.models.api.QualityProfileInfo
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe

class ReleaseTextTest :
    FunSpec({
        test("every reason against a release has a text of its own") {
            val reasons = RefusalReason.entries + null
            reasons.map { Refusal(it).text }.toSet().size shouldBe reasons.size
            reasons.forEach { reason ->
                withClue(reason) {
                    val text = Refusal(reason).text
                    text.last() shouldNotBe '.'
                    listOf("null", "()", "_").none { it in text } shouldBe true
                    // Newer servers can send values that this app doesn't expect.
                    listOf("null", "()").none { it in Refusal(reason, "", "?").text } shouldBe true
                }
            }
        }

        test("reasons tell what the release has and what it should have") {
            Refusal(RefusalReason.QUALITY_NOT_WANTED, "720p WEB-DL").text shouldBe "720p WEB-DL isn't in the policy"
            Refusal(RefusalReason.TOO_SMALL, "300000000", "1500000000").text shouldBe
                "It's too small for its quality (300 MB, at least 1.5 GB)"
            Refusal(RefusalReason.TOO_LARGE, "60000000000").text shouldBe "It's too large (60.0 GB)"
            Refusal(RefusalReason.TOO_FEW_SEEDERS, "0", "3").text shouldBe "It has too few seeders (0 of 3)"
            Refusal(RefusalReason.OTHER_LANGUAGE, "deu fra", "eng").text shouldBe "It's in German, French instead of English"
            Refusal(RefusalReason.OTHER_LANGUAGE, "MULTI", "eng").text shouldBe "It may not be in English"
            Refusal(RefusalReason.NO_CLIENT, expected = "USENET").text shouldBe "No download client is set up for Usenet"
            Refusal(RefusalReason.NOT_ENOUGH_SPACE, "20000000000", "5000000000").text shouldBe
                "There isn't enough space (20.0 GB needed, 5.0 GB free)"
        }

        test("every problem of a site has a text of its own") {
            val problems = ProviderProblem.entries + null
            problems.map { it.text }.toSet().size shouldBe problems.size
        }

        test("a site only has all categories when none is missing") {
            val all = SearchCategory.entries.map { it.name }
            siteCategoriesText(all) shouldBe "All categories"
            siteCategoriesText((all - setOf("MOVIES", "SHOWS")).take(6)) shouldBe "6 categories"
            siteCategoriesText(listOf("SHOWS", "MOVIES")) shouldBe "Movies, shows"
            siteCategoriesText(listOf("NEWER")).shouldBeNull()
        }

        test("the highest resolution is named, also when another one is preferred") {
            fun text(vararg qualities: String) =
                QualityProfileInfo(QualityProfileId("profile"), "Profile", qualities = qualities.map { listOf(it) }).qualitiesText
            text("720p WEB-DL", "1080p WEB-DL", "2160p WEB-DL") shouldBe "Up to 2160p"
            text("1080p WEB-DL", "720p WEB-DL", "DVD") shouldBe "Up to 1080p"
            text("720p WEB-DL", "1080p WEB-DL") shouldBe "720p, otherwise 1080p"
        }
    })
