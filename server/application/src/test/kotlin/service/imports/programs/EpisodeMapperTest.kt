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
package anystream.service.imports.programs

import anystream.models.MetadataId
import anystream.models.OrderPlace
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus

private val start = LocalDate(2020, 1, 6)
private val words = listOf("Amber", "Birch", "Cedar", "Dune", "Ember", "Fjord", "Grove", "Harbor", "Island", "Jungle", "Kelp", "Lagoon")

private fun day(number: Int): LocalDate = start.plus(number, DateTimeUnit.DAY)

private fun there(
    season: Int,
    number: Int,
    title: String? = null,
    airsOn: LocalDate? = null,
) = EpisodeThere(season * 100 + number, season, number, title, airsOn)

private fun here(
    season: Int,
    number: Int,
    title: String? = null,
    airsOn: LocalDate? = null,
) = EpisodeHere(id(season, number), season, number, title, airsOn)

private fun id(
    season: Int,
    number: Int,
) = MetadataId("s${season}e$number")

private fun file(
    there: List<Int>,
    here: MetadataId,
    secondHere: MetadataId? = null,
) = SharedFile(there.toSet(), setOfNotNull(here, secondHere))

/** One episode a week, the [number]th of the show. */
private fun date(number: Int): LocalDate = day(number * 7)

class EpisodeMapperTest :
    FunSpec({
        test("shows that are the same on both sides need no other order") {
            val map = EpisodeMapper.map(
                there = (1..10).map { there(1, it, words[it], date(it)) },
                here = (1..10).map { here(1, it, words[it], date(it)) },
                files = emptyList(),
            )
            map.certain shouldBe (1..10).associate { 100 + it to listOf(id(1, it)) }
            map.unclear.shouldBeEmpty()
            map.onlyHere.shouldBeEmpty()
            map.isPossible shouldBe true
            map.needsAiredOrder shouldBe false
        }

        test("the number alone is never enough") {
            val map = EpisodeMapper.map(listOf(there(1, 1, "Amber")), listOf(here(1, 1, "Bernstein")), emptyList())
            map.certain.shouldBeEmpty()
            map.unclear.single().run {
                reason shouldBe UnclearReason.NOT_ENOUGH
                candidates shouldBe setOf(id(1, 1))
            }
            map.onlyHere.shouldBeEmpty()
            map.unclearHere shouldBe setOf(id(1, 1))
            map.isPossible shouldBe false
            map.needsAiredOrder shouldBe true
        }

        test("a file is one fact and needs another one") {
            fun map(title: String?) =
                EpisodeMapper.map(listOf(there(1, 5, title)), listOf(here(2, 1, "Amber")), listOf(file(listOf(105), id(2, 1))))
            map("Amber").certain shouldBe mapOf(105 to listOf(id(2, 1)))
            map(null).certain.shouldBeEmpty()
        }

        test("the number of a file doesn't count when everything else is different") {
            fun map(airsOn: LocalDate) =
                EpisodeMapper.map(
                    listOf(there(1, 1, "Amber", date(1))),
                    listOf(here(1, 1, "Birch", airsOn)),
                    listOf(file(listOf(101), id(1, 1))),
                )
            map(date(5)).certain.shouldBeEmpty()
            map(date(1)).certain shouldBe mapOf(101 to listOf(id(1, 1)))
        }

        test("seasons that are split in another way are found by title and date") {
            val map = EpisodeMapper.map(
                there = (1..10).map { there(1, it, words[it], date(it)) },
                here = (1..5).map { here(1, it, words[it], date(it)) } + (6..10).map { here(2, it - 5, words[it], date(it)) },
                files = emptyList(),
            )
            map.certain.getValue(106) shouldContainExactly listOf(id(2, 1))
            map.certain.size shouldBe 10
        }

        test("the order that Sonarr counts by wins over the others") {
            val there = listOf(there(1, 1, null, date(1)), there(1, 2, null, date(9)))
            val here = listOf(here(1, 1, "Amber", date(1)), here(1, 2, "Birch", date(2)), here(1, 3, "Cedar", date(9)))
            EpisodeMapper.map(there, here, emptyList()).certain shouldBe mapOf(101 to listOf(id(1, 1)))
            val aired = listOf(OrderPlace(1, 1, id(1, 1)), OrderPlace(1, 2, id(1, 3)), OrderPlace(1, 3, null))
            val map = EpisodeMapper.map(there, here, emptyList(), aired = aired)
            map.certain shouldBe mapOf(101 to listOf(id(1, 1)), 102 to listOf(id(1, 3)))
            map.onlyHere shouldBe setOf(id(1, 2))
            map.needsAiredOrder shouldBe false
        }

        test("a number that only the order of Sonarr has isn't replaced by another order") {
            val aired = listOf(OrderPlace(1, 1, null))
            val map = EpisodeMapper.map(listOf(there(1, 1, null, date(1))), listOf(here(1, 1, null, date(1))), emptyList(), aired = aired)
            map.certain.shouldBeEmpty()
        }

        test("a title that belongs to another episode is a contradiction") {
            val map = EpisodeMapper.map(
                there = listOf(there(1, 1, "Amber", date(1)), there(1, 2, "Birch", date(2))),
                here = listOf(here(1, 1, "Birch", date(1)), here(1, 2, "Amber", date(2))),
                files = emptyList(),
            )
            map.certain.shouldBeEmpty()
            map.unclear.map { it.reason }.distinct() shouldContainExactly listOf(UnclearReason.CONTRADICTION)
        }

        test("a file that was matched with the wrong episode here makes both unclear") {
            val map = EpisodeMapper.map(
                there = (1..5).map { there(1, it, words[it], date(it)) },
                here = (1..5).map { here(1, it, words[it], date(it)) },
                files = listOf(file(listOf(101), id(1, 2))),
            )
            map.certain.keys shouldBe setOf(103, 104, 105)
            map.isPossible shouldBe true
        }

        test("two parts that are one episode here are only certain with the same file and both titles") {
            val there = listOf(there(1, 1, "The Trial (1)", date(1)), there(1, 2, "The Trial (2)", date(1)), there(1, 3, "Cedar", date(2)))
            val here = listOf(here(1, 1, "The Trial", date(1)), here(1, 2, "Cedar", date(2)))
            EpisodeMapper.map(there, here, emptyList()).run {
                certain shouldBe mapOf(103 to listOf(id(1, 2)))
                unclear.map { it.reason } shouldContainExactly listOf(UnclearReason.DIVIDED, UnclearReason.DIVIDED)
                unclearHere shouldBe setOf(id(1, 1))
            }
            EpisodeMapper.map(there, here, listOf(file(listOf(101, 102), id(1, 1)))).certain shouldBe
                mapOf(101 to listOf(id(1, 1)), 102 to listOf(id(1, 1)), 103 to listOf(id(1, 2)))
        }

        test("one episode that is two here is only certain with the same file and both titles") {
            val here = listOf(here(1, 1, "Amber", date(1)), here(1, 2, "Birch", date(1)))
            val both = listOf(id(1, 1), id(1, 2))

            fun map(
                title: String,
                hasFile: Boolean,
            ) = EpisodeMapper.map(
                listOf(there(1, 1, title, date(1))),
                here,
                if (hasFile) listOf(SharedFile(setOf(101), both.toSet())) else emptyList(),
            )
            map("Amber / Birch", hasFile = true).certain shouldBe mapOf(101 to both)
            map("Amber / Birch", hasFile = false).certain.shouldBeEmpty()
            map("Amber", hasFile = true).unclear.single().candidates shouldContainExactlyInAnyOrder both
        }

        test("a file with two episodes on both sides is paired in order") {
            val map = EpisodeMapper.map(
                there = listOf(there(1, 2, "Birch"), there(1, 1, "Amber")),
                here = listOf(here(3, 2, "Birch"), here(3, 1, "Amber")),
                files = listOf(file(listOf(102, 101), id(3, 1), id(3, 2))),
            )
            map.certain shouldBe mapOf(101 to listOf(id(3, 1)), 102 to listOf(id(3, 2)))
        }

        test("the part of a title is only a part when the others don't have it") {
            val map = EpisodeMapper.map(
                there = listOf(there(1, 1, "The Trial (1)", date(1)), there(1, 2, "The Trial (2)", date(2))),
                here = listOf(here(1, 1, "The Trial", date(1)), here(1, 2, "The Trial (2)", date(2))),
                files = emptyList(),
            )
            map.certain shouldBe mapOf(101 to listOf(id(1, 1)), 102 to listOf(id(1, 2)))
        }

        test("two episodes on one day need their title") {
            val map = EpisodeMapper.map(
                there = listOf(there(1, 1, "Amber", date(1)), there(1, 2, "TBA", date(1))),
                here = listOf(here(1, 1, "Amber", date(1)), here(1, 2, "Birch", date(1))),
                files = emptyList(),
            )
            map.certain shouldBe mapOf(101 to listOf(id(1, 1)))
        }

        test("a daily show is found by its days, whatever the numbers are") {
            val map = EpisodeMapper.map(
                there = (1..8).map { there(2020, it, words[it], day(it)) },
                here = (1..8).map { here(1, it + 20, words[it], day(it)) },
                files = emptyList(),
            )
            map.certain shouldBe (1..8).associate { 202_000 + it to listOf(id(1, it + 20)) }
        }

        test("a day of another time zone counts, a later one doesn't") {
            fun map(days: Int) =
                EpisodeMapper.map(listOf(there(1, 1, null, day(10))), listOf(here(1, 1, null, day(10 + days))), emptyList()).certain.size
            map(1) shouldBe 1
            map(-1) shouldBe 1
            map(2) shouldBe 0
        }

        test("equal titles say nothing") {
            val there = listOf(there(1, 1, "Amber"), there(1, 2, "Amber"))
            val here = listOf(here(1, 1, "Amber"), here(1, 2, "Amber"))
            EpisodeMapper.map(there, here, emptyList()).certain.shouldBeEmpty()
        }

        test("an announced episode follows the others of its season") {
            fun map(last: EpisodeHere) =
                EpisodeMapper.map(
                    there = (1..3).map { there(1, it, words[it], date(it)) } + there(1, 4, "TBA"),
                    here = (1..3).map { here(1, it, words[it], date(it)) } + last,
                    files = emptyList(),
                )
            map(here(1, 4)).certain.getValue(104) shouldContainExactly listOf(id(1, 4))
            map(here(1, 5)).run {
                unclear.single().reason shouldBe UnclearReason.NOT_HERE
                isPossible shouldBe true
                needsAiredOrder shouldBe false
            }
        }

        test("an announced episode isn't certain when the season has other numbers") {
            val map = EpisodeMapper.map(
                there = (1..3).map { there(1, it, words[it], date(it)) } + there(1, 4, "TBA"),
                here = (1..3).map { here(1, it + 1, words[it], date(it)) } + here(1, 1, "Kelp", date(0)),
                files = emptyList(),
            )
            map.certain.keys shouldBe setOf(101, 102, 103)
        }

        test("specials need two facts besides their number") {
            val here = listOf(here(0, 1, "Amber", date(1)), here(0, 7, "Birch", date(2)))
            val map = EpisodeMapper.map(
                there = listOf(there(0, 1, null, date(1)), there(0, 2, "Birch", date(2)), there(0, 3, "Cedar", date(8))),
                here = here,
                files = emptyList(),
            )
            map.certain shouldBe mapOf(2 to listOf(id(0, 7)))
            map.unclear.map { it.reason } shouldContainExactly listOf(UnclearReason.NOT_ENOUGH, UnclearReason.NOT_HERE)
            // They don't decide about the show.
            map.isPossible shouldBe true
        }

        test("absolute numbers are found by title and date") {
            val map = EpisodeMapper.map(
                there = (1..12).map { there((it - 1) / 4 + 1, (it - 1) % 4 + 1, words[it - 1], date(it)) },
                here = (1..12).map { here(1, it, words[it - 1], date(it)) },
                files = emptyList(),
            )
            map.certain.size shouldBe 12
            map.certain.getValue(201) shouldContainExactly listOf(id(1, 5))
        }

        test("a show isn't possible when less than half is certain") {
            fun map(certain: Int) =
                EpisodeMapper.map(
                    there = (1..10).map { there(1, it, words[it], date(it).takeIf { _ -> it <= certain }) },
                    here = (1..10).map { here(1, it, if (it <= certain) words[it] else null, date(it)) },
                    files = emptyList(),
                )
            map(5).isPossible shouldBe true
            map(4).isPossible shouldBe false
        }
    })
