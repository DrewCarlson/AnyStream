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
package anystream.metadata.core

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.io.IOException

class SearchRankingTest :
    FunSpec({
        fun List<Pair<String, Int?>>.best(
            title: String,
            year: Int?,
        ) = bestMatch(title, year, { it.first }, { it.second })

        test("the exact title and year win over the first result") {
            val results = listOf("The Karate Kid" to 1984, "The Karate Kid" to 2010, "The Kid" to 2000, "The Kid" to 1921)
            results.best("The Kid", 1921) shouldBe ("The Kid" to 1921)
            results.best("The Kid", null) shouldBe ("The Kid" to 2000)
            results.best("Karate Kid", 2009) shouldBe ("The Karate Kid" to 2010)
        }

        test("spelling differences don't matter") {
            val results = listOf("Other" to 2001, "Amélie" to 2001)
            results.best("Amelie", 2001) shouldBe ("Amélie" to 2001)
            listOf("Spider" to 2002, "Spider-Man" to 2002).best("Spiderman", 2002) shouldBe ("Spider-Man" to 2002)
            listOf("Fast" to 2001, "Fast and Furious" to 2009).best("Fast & Furious", 2009) shouldBe
                ("Fast and Furious" to 2009)
        }

        test("a sequel can have its number as a superscript") {
            hasSameWords("Alien 3", "Alien³") shouldBe true
            withSuperscript("Alien 3") shouldBe "Alien³"
            withSuperscript("Alien").shouldBeNull()
            withSuperscript("Apollo 13").shouldBeNull()
        }

        test("a wrong year doesn't lead to another title") {
            listOf("The Crown" to 2016, "Crown Lake" to 2019).best("The Crown", 2019) shouldBe ("The Crown" to 2016)
        }

        test("a year can be part of the title") {
            listOf("Wonder Woman" to 2017, "Wonder Woman 1984" to 2020).best("Wonder Woman", 1984) shouldBe
                ("Wonder Woman 1984" to 2020)
        }

        test("the first result is trusted when the file has its original title") {
            val downfall = listOf("Downfall" to 2004, "Der Untergang der Titanic" to 2003)
            downfall.best("Der Untergang", 2004) shouldBe ("Downfall" to 2004)
            downfall.best("Der Untergang", null) shouldBe ("Downfall" to 2004)
            val birdman = listOf("Birdman or (The Unexpected Virtue of Ignorance)" to 2014, "Birdman" to 2015)
            birdman.best("Birdman", 2014) shouldBe birdman.first()
        }

        test("titles that end in a year are searched with it") {
            suspend fun find(
                title: String,
                year: Int,
                results: Map<String, List<Pair<String, Int?>>>,
            ) = findBestMatch(title, year, { it.first }, { it.second }) { results[it].orEmpty() }
            val godzilla = listOf("Godzilla" to 2014)
            find("Godzilla", 2000, mapOf("Godzilla" to godzilla, "Godzilla 2000" to listOf("Godzilla 2000" to 1999))) shouldBe
                ("Godzilla 2000" to 1999)
            find("Godzilla", 2000, mapOf("Godzilla" to godzilla, "Godzilla 2000" to listOf("Other" to 2000))) shouldBe
                godzilla.single()
        }

        test("a title can have another name in other countries") {
            val otherTitles = mapOf(
                "The 47 Masterless Samurai" to listOf("47 Samurai"),
                "Chûshingura" to listOf("47 Ronin", "47 Samurai"),
                "47 Ronin" to listOf("47 Samurai"),
                "Aliens" to listOf("Alien 2"),
            )
            val loaded = mutableListOf<String>()

            suspend fun List<Pair<String, Int?>>.find(
                title: String,
                year: Int?,
            ): String? {
                loaded.clear()
                return findByOtherTitle(
                    title,
                    year,
                    { it.first },
                    { it.second },
                    { it.first.also(loaded::add) },
                    { otherTitles[it].orEmpty() },
                )
            }

            val samurai = listOf("The 47 Masterless Samurai" to 1959, "47 Ronin" to 2013, "Chûshingura" to 1962, "The 47 Ronin" to 1941)
            samurai.find("47 Samurai", 1962) shouldBe "Chûshingura"
            loaded shouldBe listOf("Chûshingura")
            samurai.find("47 Samurai", 1963) shouldBe "Chûshingura"
            samurai.find("47 Samurai", 1980).shouldBeNull()
            samurai.find("Something Else", 1962).shouldBeNull()
            // Several films have this name.
            samurai.find("47 Samurai", null).shouldBeNull()
            listOf("Chûshingura" to 1962, "Other" to 2000).find("47 Samurai", null) shouldBe "Chûshingura"

            samurai.find("47 Ronin", 2013).shouldBeNull()
            samurai.find("Chushingura", 1961).shouldBeNull()
            listOf("Wonder Woman 1984" to 2020, "Other" to 1984).find("Wonder Woman", 1984).shouldBeNull()
            loaded shouldBe emptyList()

            List(10) { "Title $it" to 2000 }.find("Other", 2000).shouldBeNull()
            loaded.size shouldBe 3
        }

        test("a part of a film isn't taken for the one of the year before") {
            val parts = listOf("Kill Bill: Vol. 1" to 2003, "Kill Bill: Vol. 2" to 2004)
            val load: suspend (Pair<String, Int?>) -> String = { it.first }
            parts
                .findByOtherTitle("Kill Bill", 2004, { it.first }, { it.second }, load) {
                    if ("1" in
                        it
                    ) {
                        listOf("Kill Bill")
                    } else {
                        emptyList()
                    }
                }.shouldBeNull()
            parts.best("Kill Bill", 2004) shouldBe parts.last()
        }

        test("the exact title of the year before wins over an unrelated one") {
            listOf("Other" to 2007, "The Host" to 2006).best("The Host", 2007) shouldBe ("The Host" to 2006)
        }

        test("titles that can't be loaded are skipped, unless they may be the right one") {
            suspend fun List<Pair<String, Int?>>.find(title: String) =
                findByOtherTitle(title, 1962, { it.first }, { it.second }, {
                    if (it.first ==
                        "Broken"
                    ) {
                        throw IOException()
                    } else {
                        it.first
                    }
                }) {
                    if (it == "Chûshingura") listOf("47 Samurai") else emptyList()
                }
            val broken = "Broken" to 1962
            listOf(broken, "Chûshingura" to 1962).find("47 Samurai") shouldBe "Chûshingura"
            listOf(broken, "Some Film Extended" to 1962).find("Some Film").shouldBeNull()
            shouldThrow<IOException> { listOf(broken, "Other" to 1962).find("47 Samurai") }
        }

        test("unclear results keep the order of the provider") {
            listOf("First" to null, "Second" to null).best("Something else", 2001) shouldBe ("First" to null)
            emptyList<Pair<String, Int?>>().best("Anything", null).shouldBeNull()
        }
    })
