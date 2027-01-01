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
package anystream.presentation.policies

import anystream.models.api.PolicyChoice
import anystream.models.api.PolicyChoiceInfo
import anystream.models.api.PolicyInfo
import anystream.models.api.PolicyItem
import anystream.models.api.PolicyItemInfo
import anystream.models.api.PolicyUse
import anystream.models.api.ReleaseScore
import anystream.models.api.ReleaseScorePart
import anystream.models.api.ScoredRelease
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

class PolicyTextTest :
    FunSpec({
        val fox = FakePolicies.fox
        val lynx = FakePolicies.lynx
        val names = PolicyNames(FakePolicies.items)

        test("a pick is explained by the items that made the difference") {
            explainPick(fox, lynx) shouldBe
                "FOX wins over LYNX because of the same group, although LYNX is better in video codec."
            val owl = FakePolicies.release("OWL", 60, mapOf("picture" to 10.0, "codec" to 3.0))
            explainPick(fox, owl) shouldBe
                "FOX wins over OWL because of language and the same group, although OWL is better in video codec."
            val small = FakePolicies.release("OWL", 60, mapOf("picture" to 10.0, "language" to 5.0))
            explainPick(lynx, small) shouldBe "LYNX wins over OWL because of video codec."
            explainPick(lynx, FakePolicies.release("OWL", 70, mapOf("group_before" to 5.0, "picture" to 5.0))) shouldBe
                "LYNX wins over OWL because of picture quality and language, although OWL is of the same group."
        }

        test("what a policy doesn't decide isn't said to be its reason") {
            explainPick(lynx, fox) shouldBe "LYNX wins over FOX because FOX has too few seeders, although it fits better."
            val equal = FakePolicies.release("OWL", 87, mapOf("picture" to 10.0, "language" to 5.0, "group_before" to 5.0))
            explainPick(fox, equal) shouldBe "FOX and OWL fit equally well. A corrected release or the one with more seeders is taken."
        }

        test("a worse release of the same group is taken for the season, and not for seeders that the other one has") {
            fun ofGroup(
                codec: String,
                points: Double,
            ) = FakePolicies.release(
                "FOX",
                80,
                mapOf("picture" to 10.0, "language" to 5.0, "group_before" to 5.0, "codec" to points),
                listOf("1080p WEB", codec),
            )
            val usual = ofGroup("H.264", 1.0)
            val better = ofGroup("AV1", 3.0)
            explainPick(usual, better, isForSeeders = false) shouldBe "FOX (H.264) wins over FOX (AV1) because it's more like " +
                "the other files of the season, although FOX (AV1) fits better."
            explainPick(usual, better, isForSeeders = true) shouldBe
                "FOX (H.264) wins over FOX (AV1) because FOX (AV1) has too few seeders, although it fits better."
            explainPick(lynx, fox, isForSeeders = false) shouldBe "LYNX is taken, although FOX fits better."
        }

        test("only subtitles in other languages are a reason, also with more points") {
            val foreign = fox.run {
                ScoredRelease(
                    title,
                    labels,
                    ReleaseScore(score.percent, score.parts, hasOnlyForeignSubtitles = true),
                )
            }
            explainPick(lynx, foreign) shouldBe "LYNX wins over FOX because FOX only has subtitles in other languages."
            explainPick(foreign, lynx) shouldBe explainPick(fox, lynx)
        }

        test("releases of one group are told apart, and those without a group too") {
            val small = FakePolicies.release("FOX", 50, mapOf("language" to 5.0, "group_before" to 5.0), listOf("720p WEB"))
            explainPick(fox, small) shouldBe "FOX (1080p WEB) wins over FOX (720p WEB) because of picture quality."
            val unknown = ScoredRelease("Winter Bakery", emptyList(), small.score)
            explainPick(fox, unknown) shouldBe "FOX wins over the next release because of picture quality."
        }

        test("nothing, or only one release, can fit") {
            explainPicks(emptyList()) shouldBe "There are no releases to compare."
            explainPicks(listOf(FakePolicies.heron)) shouldBe "No release fits this policy."
            explainPicks(listOf(fox, FakePolicies.heron)) shouldBe "FOX is taken. No other release fits this policy."
            explainPick(fox, FakePolicies.heron) shouldBe "FOX wins over HERON because the policy refuses 4K."
        }

        test("the parts of a score leave out what is off") {
            val parts = listOf(
                ReleaseScorePart("codec", "Video codec", 1.5, 3, "HEVC"),
                ReleaseScorePart("hdr", "HDR", 0.0, 0, "HDR10"),
                ReleaseScorePart("speakers", "Speakers", 0.0, 3),
            )
            val model = ReleaseScore(25, parts).toModel(anystream.models.api.NumberStyle.English)
            model.text shouldBe "25%"
            model.parts.map { it.label } shouldContainExactly listOf("Video codec: HEVC", "Speakers: not in the name")
            model.parts.map { it.points } shouldContainExactly listOf("1.5 / 3", "0 / 3")
            model.parts.first().share shouldBe 0.5f
            ReleaseScore(25, parts, refused = "4K").toModel().text shouldBe "Refused: 4K"
        }

        test("an item is described by its order and what happens without the first choice") {
            val (picture, language, _, group, codec) = FakePolicies.shows.policy.items
            names.summary(picture) shouldBe "1080p, then 720p · never 4K · replaced later"
            names.summary(language) shouldBe "Original and English, then original · replaced later"
            names.summary(group) shouldBe "Same group, then other groups · waits, then replaced later"
            names.summary(codec) shouldBe "AV1, then HEVC, then H.264"
            names.summary(FakePolicies.item("group", 3, never = listOf("FOX", "OWL"))) shouldBe "Never FOX or OWL"
            names.summary(FakePolicies.item("group", 3)) shouldBe "Nothing chosen yet"
            names.choice("language", "original+deu") shouldBe "Original and German"
            names.choice("group", "FOX") shouldBe "FOX"
        }

        test("a policy is described by what it wants most, without what isn't known") {
            names.summary(FakePolicies.shows.policy.items) shouldBe "1080p, original and English, same group, AV1"
        }

        test("a policy names what it never takes, and doesn't name one quality when it takes all") {
            val codec = PolicyItem("codec", 3, listOf(PolicyChoice("av1"), PolicyChoice("h264", isNever = true)))
            names.summary(listOf(FakePolicies.item("picture", 10, "1080p"), codec)) shouldBe "1080p, AV1 · never H.264"
            val resolutions = listOf("2160p", "1080p", "720p", "sd")
            val all = PolicyNames(
                listOf(PolicyItemInfo("picture", "Picture quality", "", resolutions.map { PolicyChoiceInfo(it, it) }, item = codec)),
            )
            all.summary(listOf(PolicyItem("picture", 10, resolutions.map { PolicyChoice(it) }))) shouldBe "Any quality"
        }

        test("only some sources of each resolution aren't any quality") {
            val resolutions = listOf("2160p", "1080p", "720p")
            val sources = resolutions.flatMap { listOf("$it/web", "$it/bluray") }
            val values = resolutions + sources + "sd"
            val item = PolicyItem("picture", 10, emptyList())
            val known = PolicyNames(
                listOf(PolicyItemInfo("picture", "Picture quality", "", values.map { PolicyChoiceInfo(it, it) }, item = item)),
            )

            fun summary(choices: List<String>) = known.summary(listOf(PolicyItem("picture", 10, choices.map { PolicyChoice(it) })))
            summary(listOf("2160p/web", "1080p/web", "720p/web", "sd")) shouldBe "2160p/web"
            summary(resolutions + "sd") shouldBe "Any quality"
            summary(sources + "sd") shouldBe "Any quality"
        }

        test("an unknown value isn't refused by the name of its item") {
            val parts = listOf(ReleaseScorePart("picture", "Picture quality", 0.0, 10))
            ReleaseScore(0, parts, refused = "Picture quality").toModel().text shouldBe "Refused: unknown picture quality"
        }

        test("a policy says what it is used for") {
            fun text(
                vararg uses: PolicyUse?,
                titles: Int = 0,
            ) = PolicyInfo(FakePolicies.shows.id, "A", FakePolicies.shows.policy, titleCount = titles, uses = uses.toList()).usesText
            text(PolicyUse.SHOWS) shouldBe "Used for all shows, except anime and those with their own policy."
            text(PolicyUse.MOVIES, PolicyUse.SHOWS, PolicyUse.ANIME) shouldBe "Used for movies, shows and anime."
            text(PolicyUse.SECOND_MOVIES) shouldBe "Used for the second version of movies."
            text(null, titles = 1) shouldBe "Used for 1 title."
            text() shouldBe "Not used yet."
        }

        test("the group is at the end of a name") {
            groupInName("Winter.Bakery.S02E05.1080p.WEB-DL-FOX") shouldBe "FOX"
            groupInName("Winter.Bakery.S02E05.1080p.WEB-DL-FOX.mkv") shouldBe "FOX"
            listOf(
                "Winter Bakery",
                "Copper.Weather.2024.2160p.WEB-DL",
                "Copper.Weather.2024.1080p.BluRay.DTS-HD",
                "Copper.Weather.2024.1080p.Blu-Ray",
                "Copper.Weather.2024.1080p.WEB-DL.mkv",
            ).forEach { groupInName(it).shouldBeNull() }
        }
    })
