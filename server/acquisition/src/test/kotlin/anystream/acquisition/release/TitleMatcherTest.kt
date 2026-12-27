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
package anystream.acquisition.release

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe

class TitleMatcherTest :
    FunSpec({
        fun movie(
            vararg names: String,
            year: Int? = 2020,
            otherYears: Set<Int> = emptySet(),
        ) = KnownTitle(names.toSet(), isShow = false, year = year, otherYears = otherYears)

        fun show(
            vararg names: String,
            year: Int? = 2019,
            countries: Set<String> = emptySet(),
            seasonNames: Map<String, Int> = emptyMap(),
        ) = KnownTitle(names.toSet(), isShow = true, year = year, countries = countries, seasonNames = seasonNames)

        fun KnownTitle.match(
            release: String,
            vararg others: KnownTitle,
        ): TitleMatch = TitleMatcher(this, others.toList()).match(TEST_PARSER.parse(release).shouldNotBeNull())

        test("only the complete title counts") {
            val river = movie("Quiet River")
            river.match("Quiet.River.2020.1080p.WEB.H264-FOX") shouldBe TitleMatch.EXACT
            river.match("The.Quiet.River.2020.1080p.WEB.H264-FOX") shouldBe TitleMatch.OTHER_TITLE
            river.match("Quiet.River.Returns.2020.1080p.WEB.H264-FOX") shouldBe TitleMatch.OTHER_TITLE
        }

        test("spelling doesn't matter") {
            movie("Copper & Salt").match("Copper.and.Salt.2020.1080p.WEB.H264-FOX") shouldBe TitleMatch.EXACT
            movie("Nora’s Lamp: The Return").match("Noras.Lamp.The.Return.2020.1080p.WEB.H264-FOX") shouldBe TitleMatch.EXACT
            movie("S.A.L.T.").match("SALT.2020.1080p.WEB.H264-FOX") shouldBe TitleMatch.EXACT
            movie("Harbor IV").match("Harbor.4.2020.1080p.WEB.H264-FOX") shouldBe TitleMatch.EXACT
            movie("Dust: Part One").match("Dust.Part.1.2020.1080p.WEB.H264-FOX") shouldBe TitleMatch.EXACT
            movie("Müde Vögel").match("Muede.Voegel.2020.German.1080p.WEB.H264-FOX") shouldBe TitleMatch.EXACT
            movie("Müde Vögel").match("Mude.Vogel.2020.German.1080p.WEB.H264-FOX") shouldBe TitleMatch.EXACT
            movie("Harbor II").match("Harbor.III.2020.1080p.WEB.H264-FOX") shouldBe TitleMatch.OTHER_TITLE
        }

        test("knows other names") {
            val river = movie("Quiet River", "Stiller Fluss")
            river.match("Stiller.Fluss.2020.German.1080p.WEB.H264-FOX") shouldBe TitleMatch.EXACT
            movie("Stiller Fluss").match("Quiet River AKA Stiller Fluss 2020 1080p WEB-DL x264-FOX") shouldBe TitleMatch.EXACT
        }

        test("the year has to fit") {
            val river = movie("Quiet River", year = 2020, otherYears = setOf(2021))
            river.match("Quiet.River.1979.1080p.BluRay.x264-FOX") shouldBe TitleMatch.OTHER_YEAR
            river.match("Quiet.River.2021.1080p.BluRay.x264-FOX") shouldBe TitleMatch.EXACT
            river.match("Quiet.River.2021.1080p.BluRay.x264-FOX", movie("Quiet River", year = 2021)) shouldBe TitleMatch.OTHER_YEAR
            val other = movie("Quiet River", year = 2022, otherYears = setOf(2021))
            river.match("Quiet.River.2021.1080p.BluRay.x264-FOX", other) shouldBe TitleMatch.UNCERTAIN
            river.match("Quiet.River.2020.1080p.BluRay.x264-FOX", movie("Quiet River", year = 2020)) shouldBe TitleMatch.UNCERTAIN
            movie("Quiet River", year = null).match("Quiet.River.2021.1080p.BluRay.x264-FOX") shouldBe TitleMatch.UNCERTAIN
        }

        test("a name without a year needs a unique title") {
            val river = movie("Quiet River")
            river.match("Quiet.River.1080p.BluRay.x264-FOX") shouldBe TitleMatch.EXACT
            river.match("Quiet.River.1080p.BluRay.x264-FOX", movie("Quiet River", year = 1979)) shouldBe TitleMatch.UNCERTAIN
        }

        test("a number at the end can be the year or part of the title") {
            val winter1984 = movie("Winter 1984", year = 2020)
            winter1984.match("Winter.1984.1080p.BluRay.x264-FOX") shouldBe TitleMatch.EXACT
            winter1984.match("Winter.1984.2020.1080p.BluRay.x264-FOX") shouldBe TitleMatch.EXACT
            val winter = movie("Winter", year = 1984)
            winter.match("Winter.1984.1080p.BluRay.x264-FOX") shouldBe TitleMatch.EXACT
            winter.match("Winter.1984.1080p.BluRay.x264-FOX", winter1984) shouldBe TitleMatch.UNCERTAIN
            winter1984.match("Winter.1984.1080p.BluRay.x264-FOX", winter) shouldBe TitleMatch.UNCERTAIN
        }

        test("a language can be part of the title") {
            val release = "Winter.Polish.1080p.BluRay.x264-FOX"
            movie("Winter").match(release) shouldBe TitleMatch.UNCERTAIN
            movie("Winter Polish").match(release) shouldBe TitleMatch.EXACT
        }

        test("a part belongs to the title of a movie, but not of a show") {
            val release = "Dust.Part.One.1080p.WEB.H264-FOX"
            movie("Dust Part One").match(release) shouldBe TitleMatch.EXACT
            movie("Dust").match(release) shouldBe TitleMatch.OTHER_TITLE
            show("Dust").match(release) shouldBe TitleMatch.EXACT
        }

        test("episodes are never a movie") {
            movie("Quiet River").match("Quiet.River.S01E02.1080p.WEB.H264-FOX") shouldBe TitleMatch.OTHER_TITLE
            movie("Quiet River").match("Quiet.River.S01.1080p.WEB.H264-FOX") shouldBe TitleMatch.OTHER_TITLE
        }

        test("countries tell shows apart") {
            val american = show("Silver Coast", countries = setOf("US"))
            val british = show("Silver Coast", year = 2005, countries = setOf("GB"))
            val release = "Silver.Coast.US.S01E02.1080p.WEB.H264-FOX"
            american.match(release, british) shouldBe TitleMatch.EXACT
            british.match(release, american) shouldBe TitleMatch.OTHER_TITLE
            british.match("Silver Coast (UK) S01E02 1080p WEB-DL", american) shouldBe TitleMatch.EXACT
            american.match("Silver.Coast.S01E02.1080p.WEB.H264-FOX", british) shouldBe TitleMatch.UNCERTAIN
            american.match("Silver.Coast.2019.S01E02.1080p.WEB.H264-FOX", british) shouldBe TitleMatch.EXACT
        }

        test("finds the season by its name") {
            val garden = show("Blade Garden", seasonNames = mapOf("Blade Garden: Second Bloom" to 2, "Blade Garden" to 1))
            val release = TEST_PARSER.parse("[Foxes] Blade Garden: Second Bloom - 05 [1080p]").shouldNotBeNull()
            val matcher = TitleMatcher(garden)
            matcher.match(release) shouldBe TitleMatch.EXACT
            matcher.findSeason(release) shouldBe 2
            matcher.findSeason(TEST_PARSER.parse("[Foxes] Blade Garden - 05 [1080p]").shouldNotBeNull()).shouldBeNull()
        }

        test("titles without letters keep something to compare") {
            titleKeys("1776") shouldBe setOf("1776")
            titleKeys("&") shouldBe emptySet<String>()
            titleKeys("And") shouldBe setOf("and")
            titleKeys("100% Wool") shouldBe titleKeys("100 Percent Wool")
            titleKeys("Тихая река") shouldNotBe titleKeys("Тихая вода")
        }

        test("titles are searched without accents and punctuation") {
            searchText("Río Tranquilo: Part II") shouldBe "rio tranquilo part ii"
            searchText("Don't Look & Run!") shouldBe "dont look and run"
            searchText("Straße nach Øst") shouldBe "strasse nach ost"
            // Marks belong to the letters of other scripts.
            searchText("ガラスの森") shouldBe "ガラスの森"
            searchText("?!") shouldBe ""
        }
    })
