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

import anystream.models.MetadataId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate

class EpisodeNumbersTest :
    FunSpec({
        /** Episodes are named by their number through all seasons. */
        fun order(
            id: String,
            vararg seasonSizes: Int,
            titles: Map<Int, String> = emptyMap(),
        ): NumberedOrder {
            var count = 0
            val episodes = seasonSizes.flatMapIndexed { index, size ->
                (1..size).map { number ->
                    count++
                    NumberedEpisode(MetadataId("e$count"), index + 1, number, title = titles[count])
                }
            }
            return NumberedOrder(id, episodes)
        }

        fun EpisodeNumbers.match(
            release: String,
            namedSeason: Int? = null,
        ): EpisodeMatch = match(TEST_PARSER.parse(release).shouldNotBeNull(), namedSeason)

        fun certain(
            vararg numbers: Int,
            isPartialSeason: Boolean = false,
            seasonCount: Int = 1,
        ) = EpisodeMatch.Certain(numbers.map { MetadataId("e$it") }, isPartialSeason, seasonCount)

        fun choice(
            orderId: String,
            vararg numbers: Int,
        ) = EpisodeChoice(orderId, numbers.map { MetadataId("e$it") })

        test("reads numbers in the only order") {
            val numbers = EpisodeNumbers(listOf(order("default", 3, 3)))
            numbers.match("Silver.Coast.S02E01.1080p.WEB.H264-FOX") shouldBe certain(4)
            numbers.match("Silver.Coast.S01E02E03.1080p.WEB.H264-FOX") shouldBe certain(2, 3)
            numbers.match("Silver.Coast.S02.1080p.WEB.H264-FOX") shouldBe certain(4, 5, 6)
            numbers.match("Silver.Coast.S01-S02.1080p.WEB.H264-FOX") shouldBe certain(1, 2, 3, 4, 5, 6, seasonCount = 2)
            numbers.match("Silver.Coast.Complete.Series.1080p.WEB.H264-FOX") shouldBe certain(1, 2, 3, 4, 5, 6, seasonCount = 2)
            numbers.match("Silver.Coast.S02.Part.1.1080p.WEB.H264-FOX") shouldBe certain(4, 5, 6, isPartialSeason = true)
        }

        test("doesn't find what the show doesn't have") {
            val numbers = EpisodeNumbers(listOf(order("default", 3, 3)))
            numbers.match("Silver.Coast.S02E04.1080p.WEB.H264-FOX") shouldBe EpisodeMatch.None
            numbers.match("Silver.Coast.S02E03E04.1080p.WEB.H264-FOX") shouldBe EpisodeMatch.None
            numbers.match("Silver.Coast.S02-S03.1080p.WEB.H264-FOX") shouldBe EpisodeMatch.None
            numbers.match("Silver.Coast.S01.Extras.1080p.WEB.H264-FOX") shouldBe EpisodeMatch.None
            numbers.match("Silver.Coast.2020.1080p.WEB.H264-FOX") shouldBe EpisodeMatch.None
        }

        test("orders that agree are certain, also when one doesn't have the season") {
            val numbers = EpisodeNumbers(listOf(order("default", 3, 3), order("aired", 3, 2, 1), order("absolute", 6)))
            numbers.match("Silver.Coast.S01E02.1080p.WEB.H264-FOX") shouldBe certain(2)
            numbers.match("Silver.Coast.S02E02.1080p.WEB.H264-FOX") shouldBe certain(5)
        }

        test("orders that disagree are uncertain until something decides") {
            val orders = listOf(order("default", 4, 2, titles = mapOf(5 to "Ashes", 4 to "No Signal")), order("aired", 3, 3))
            val release = "Silver.Coast.S02E01.1080p.WEB.H264-FOX"
            EpisodeNumbers(orders).match(release) shouldBe
                EpisodeMatch.Uncertain(listOf(choice("default", 5), choice("aired", 4)))
            EpisodeNumbers(orders, confirmedOrderId = "aired").match(release) shouldBe certain(4)
            EpisodeNumbers(orders).match("Silver.Coast.S02E01.Ashes.1080p.WEB.H264-FOX") shouldBe certain(5)
            EpisodeNumbers(orders).match("Silver.Coast.S02E01.Twelve.Miles.1080p.WEB.H264-FOX") shouldBe
                EpisodeMatch.Uncertain(listOf(choice("default", 5), choice("aired", 4)))
            EpisodeNumbers(orders).match("Silver.Coast.S02.1080p.WEB.H264-FOX") shouldBe
                EpisodeMatch.Uncertain(listOf(choice("default", 5, 6), choice("aired", 4, 5, 6)))
        }

        test("counts through all seasons") {
            val numbers = EpisodeNumbers(listOf(order("default", 12, 12)))
            numbers.match("[Foxes] Blade Garden - 14 [1080p]") shouldBe certain(14)
            numbers.match("[Foxes] Blade Garden - 11-14 [1080p]") shouldBe certain(11, 12, 13, 14, seasonCount = 2)
            numbers.match("[Foxes] Blade Garden - 25 [1080p]") shouldBe EpisodeMatch.None
        }

        test("numbers of the database count more than its order") {
            val episodes = listOf(
                NumberedEpisode(MetadataId("a"), 1, 1, absolute = 2),
                NumberedEpisode(MetadataId("b"), 1, 2, absolute = 1),
            )
            EpisodeNumbers(listOf(NumberedOrder("default", episodes))).match("[Foxes] Blade Garden - 01 [1080p]") shouldBe
                EpisodeMatch.Certain(listOf(MetadataId("b")))
        }

        test("the name of a season makes its numbers clear") {
            val numbers = EpisodeNumbers(listOf(order("default", 12, 12)))
            numbers.match("[Foxes] Blade Garden: Second Bloom - 05 [1080p]", namedSeason = 2) shouldBe certain(17)
            // Not all start again with 1.
            numbers.match("[Foxes] Blade Garden: Second Bloom - 17 [1080p]", namedSeason = 2) shouldBe certain(17)
            numbers.match("[Foxes] Blade Garden: Second Bloom [BD 1080p][Batch]", namedSeason = 2) shouldBe
                certain(*(13..24).toList().toIntArray())
        }

        test("both kinds of numbers have to say the same") {
            val numbers = EpisodeNumbers(listOf(order("default", 12, 12)))
            numbers.match("[Foxes] Blade Garden - S02E03 (15) [1080p]") shouldBe certain(15)
            numbers.match("[Foxes] Blade Garden - S02E03 (28) [1080p]") shouldBe certain(15)
            numbers.match("[Foxes] Blade Garden - S02E03 (16) [1080p]") shouldBe
                EpisodeMatch.Uncertain(listOf(choice("default", 15), choice("default", 16)))
        }

        test("high numbers in the first season are only a guess") {
            EpisodeNumbers(listOf(order("default", 12, 12))).match("Blade.Garden.S01E14.1080p.WEB.H264-FOX") shouldBe
                EpisodeMatch.Uncertain(listOf(choice("default", 14)))
        }

        test("finds episodes by date") {
            val monday = LocalDate(2024, 1, 15)
            val tuesday = LocalDate(2024, 1, 16)
            val episodes = listOf(
                NumberedEpisode(MetadataId("a"), 1, 1, airDate = monday),
                NumberedEpisode(MetadataId("b"), 1, 2, airDate = tuesday, title = "Jane Roe"),
                NumberedEpisode(MetadataId("c"), 1, 3, airDate = tuesday, title = "John Doe"),
                NumberedEpisode(MetadataId("special"), 0, 1, airDate = monday),
            )
            val numbers = EpisodeNumbers(listOf(NumberedOrder("default", episodes)))
            numbers.match("The.Late.Hour.2024.01.15.1080p.WEB.H264-FOX") shouldBe EpisodeMatch.Certain(listOf(MetadataId("a")))
            numbers.match("The.Late.Hour.2024.01.16.Part.2.1080p.WEB.H264-FOX") shouldBe EpisodeMatch.Certain(listOf(MetadataId("c")))
            numbers.match("The.Late.Hour.2024.01.16.Jane.Roe.1080p.WEB.H264-FOX") shouldBe EpisodeMatch.Certain(listOf(MetadataId("b")))
            numbers.match("The.Late.Hour.2024.01.16.1080p.WEB.H264-FOX") shouldBe EpisodeMatch.Uncertain(
                listOf(EpisodeChoice("default", listOf(MetadataId("b"))), EpisodeChoice("default", listOf(MetadataId("c")))),
            )
            numbers.match("The.Late.Hour.2024.01.17.1080p.WEB.H264-FOX") shouldBe EpisodeMatch.None
        }

        test("parts are episodes of the only season") {
            EpisodeNumbers(listOf(order("default", 6))).match("Silver.Coast.2of6.1080p.WEB.H264-FOX") shouldBe certain(2)
            EpisodeNumbers(listOf(order("default", 6))).match("Silver.Coast.Part.2.1080p.WEB.H264-FOX") shouldBe certain(2)
            EpisodeNumbers(listOf(order("default", 6, 6))).match("Silver.Coast.Part.2.1080p.WEB.H264-FOX") shouldBe
                EpisodeMatch.Uncertain(listOf(choice("default", 2), choice("default", 8)))
        }

        test("numbers that can be read in another way are never certain") {
            EpisodeNumbers(listOf(order("default", 6))).match("Silver.Coast.103.HDTV.XviD-FOX") shouldBe
                EpisodeMatch.Uncertain(listOf(choice("default", 3)))
            EpisodeNumbers(listOf(order("default", 6))).match("Silver.Coast.S01E03b.HDTV.XviD-FOX") shouldBe
                EpisodeMatch.Uncertain(listOf(choice("default", 3)))
        }

        test("two episodes with one number are uncertain, unless the title says which one") {
            val episodes = listOf(
                NumberedEpisode(MetadataId("a"), 1, 1, title = "Low Tide"),
                NumberedEpisode(MetadataId("b"), 1, 1, title = "High Tide"),
                NumberedEpisode(MetadataId("c"), 1, 2),
            )
            val numbers = EpisodeNumbers(listOf(NumberedOrder("default", episodes)))
            numbers.match("Silver.Coast.S01E01.1080p.WEB.H264-FOX") shouldBe EpisodeMatch.Uncertain(
                listOf(EpisodeChoice("default", listOf(MetadataId("a"))), EpisodeChoice("default", listOf(MetadataId("b")))),
            )
            numbers.match("Silver.Coast.S01E01.High.Tide.1080p.WEB.H264-FOX") shouldBe EpisodeMatch.Certain(listOf(MetadataId("b")))
            numbers.match("Silver.Coast.S01E02.1080p.WEB.H264-FOX") shouldBe EpisodeMatch.Certain(listOf(MetadataId("c")))
        }

        test("a number that only the sites have makes the others uncertain") {
            val here = order("default", 3, 3)
            val sites = NumberedOrder("sites", order("sites", 3, 3).episodes, missing = setOf(1 to 4, 2 to 3))
            val numbers = EpisodeNumbers(listOf(here, sites))
            numbers.match("Silver.Coast.S02E03.1080p.WEB.H264-FOX") shouldBe EpisodeMatch.Uncertain(listOf(choice("default", 6)))
            numbers.match("Silver.Coast.S02E02E03.1080p.WEB.H264-FOX") shouldBe EpisodeMatch.Uncertain(listOf(choice("default", 5, 6)))
            numbers.match("Silver.Coast.S02E01.1080p.WEB.H264-FOX") shouldBe certain(4)
            numbers.match("Silver.Coast.S01E04.1080p.WEB.H264-FOX") shouldBe EpisodeMatch.Uncertain(listOf(choice("default", 4)))
            // A person has said that the releases count like the library.
            numbers.withConfirmedOrder("default").match("Silver.Coast.S02E03.1080p.WEB.H264-FOX") shouldBe certain(6)
            numbers.withConfirmedOrder("sites").match("Silver.Coast.S02E02.1080p.WEB.H264-FOX") shouldBe certain(5)
        }

        test("an episode that only the sites have moves the numbers behind it") {
            val sites = NumberedOrder("sites", order("sites", 3, 3).episodes, missing = setOf(1 to 4))
            EpisodeNumbers(listOf(sites)).run {
                match("[Foxes] Silver Coast - 03 [1080p]") shouldBe certain(3)
                match("[Foxes] Silver Coast - 04 [1080p]") shouldBe EpisodeMatch.None
                match("[Foxes] Silver Coast - 05 [1080p]") shouldBe certain(4)
            }
            EpisodeNumbers(listOf(order("default", 3, 3), sites)).match("[Foxes] Silver Coast - 04 [1080p]") shouldBe
                EpisodeMatch.Uncertain(listOf(choice("default", 4)))
        }

        test("specials are found by their title") {
            val episodes = listOf(
                NumberedEpisode(MetadataId("a"), 0, 1, title = "Christmas Special"),
                NumberedEpisode(MetadataId("b"), 0, 2, title = "Behind the Coast"),
            )
            val numbers = EpisodeNumbers(listOf(NumberedOrder("default", episodes)))
            numbers.match("Silver.Coast.S05.Christmas.Special.1080p.WEB.H264-FOX") shouldBe
                EpisodeMatch.Certain(listOf(MetadataId("a")))
            numbers.match("[Foxes] Silver Coast - 11.5 [1080p]") shouldBe EpisodeMatch.None
        }

        test("the numbers of an episode in every order, the confirmed one first") {
            val numbers = EpisodeNumbers(listOf(order("default", 3, 3), order("aired", 2, 4)))
            numbers.findNumbers(MetadataId("e3")).map { it.season to it.number } shouldBe listOf(1 to 3, 2 to 1)
            numbers.findAbsoluteNumbers(MetadataId("e3")) shouldBe listOf(3)
            numbers.findNumbers(MetadataId("other")) shouldBe emptyList()

            val release = "Silver.Coast.S02E01.1080p.WEB.H264-FOX"
            numbers.withConfirmedOrder("aired").run {
                findNumbers(MetadataId("e3")).map { it.season to it.number } shouldBe listOf(2 to 1, 1 to 3)
                match(release) shouldBe certain(3)
            }
        }
    })
