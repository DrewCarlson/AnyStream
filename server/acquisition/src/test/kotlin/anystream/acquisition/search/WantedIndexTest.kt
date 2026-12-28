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
package anystream.acquisition.search

import anystream.acquisition.TestClock
import anystream.acquisition.provider.ReleaseMatch
import anystream.acquisition.release.ReleaseParser
import anystream.models.MetadataId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.comparables.shouldBeLessThan
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

class WantedIndexTest :
    FunSpec({
        val parser = ReleaseParser(TestClock())

        fun WantedIndex.find(
            title: String,
            change: ReleaseMatch.() -> Unit = {},
        ): List<String> = find(match(title, change = change), parser.parse(title)).map { it.value }

        val index = WantedIndex(
            listOf(
                IndexedTitle(MetadataId("river"), listOf("Quiet River", "Der stille Fluss"), imdbId = "tt0000123", tmdbId = 7),
                IndexedTitle(MetadataId("remake"), listOf("Quiet River")),
                IndexedTitle(MetadataId("winter"), listOf("Winter 1984")),
                IndexedTitle(MetadataId("angels"), listOf("Angels & Rivers")),
            ),
        )

        test("a movie is found by each of its names, however they're written") {
            index.find("Quiet.River.2024.1080p.WEB-DL.x264-GROUP") shouldContainExactlyInAnyOrder listOf("river", "remake")
            index.find("Der.Stille.Fluss.2024.GERMAN.1080p.WEB-DL.x264-GROUP") shouldContainExactlyInAnyOrder listOf("river")
            index.find("Winter.1984.1080p.WEB-DL.x264-GROUP") shouldContainExactlyInAnyOrder listOf("winter")
            index.find("Angels.and.Rivers.2024.1080p.WEB-DL.x264-GROUP") shouldContainExactlyInAnyOrder listOf("angels")
            index.find("Quiet.Lake.2024.1080p.WEB-DL.x264-GROUP").shouldBeEmpty()
        }

        test("the ids of a site find it as well") {
            index.find("Something.2024.1080p.WEB-DL.x264-GROUP") { imdbId = "123" } shouldContainExactlyInAnyOrder listOf("river")
            index.find("Something.2024.1080p.WEB-DL.x264-GROUP") { imdbId = "tt0000123" } shouldContainExactlyInAnyOrder listOf("river")
            index.find("Something.2024.1080p.WEB-DL.x264-GROUP") { tmdbId = 7 } shouldContainExactlyInAnyOrder listOf("river")
            // Some sites give a zero when they don't know it.
            index.find("Something.2024.1080p.WEB-DL.x264-GROUP") { imdbId = "0" }.shouldBeEmpty()
        }

        test("shows and movies with the same name are only found where they belong") {
            val both = WantedIndex(
                listOf(
                    IndexedTitle(MetadataId("movie"), listOf("Quiet River"), tmdbId = 7),
                    IndexedTitle(MetadataId("show"), listOf("Quiet River"), tmdbId = 7, tvdbId = 9, isShow = true),
                ),
            )
            val name = "Quiet.River.S01E02.1080p.WEB-DL.x264-GROUP"

            fun find(
                title: String,
                isShow: Boolean?,
                change: ReleaseMatch.() -> Unit = {},
            ) = both.find(match(title, change = change), parser.parse(title), isShow).map { it.value }
            find(name, isShow = true) shouldContainExactlyInAnyOrder listOf("show")
            find(name, isShow = false) shouldContainExactlyInAnyOrder listOf("movie")
            find(name, isShow = null) shouldContainExactlyInAnyOrder listOf("movie", "show")
            find("Something.S01E02.1080p.WEB-DL.x264-GROUP", isShow = true) { tmdbId = 7 } shouldContainExactlyInAnyOrder listOf("show")
            find("Something.S01E02.1080p.WEB-DL.x264-GROUP", isShow = true) { tvdbId = 9 } shouldContainExactlyInAnyOrder listOf("show")
        }

        test("a show is also found with a country behind its name, which can be another one") {
            val shows = WantedIndex(listOf(IndexedTitle(MetadataId("show"), listOf("Quiet River"), isShow = true)))
            shows.find("Quiet.River.US.S01E02.1080p.WEB-DL.x264-GROUP") shouldContainExactlyInAnyOrder listOf("show")
        }

        test("thousands of movies with many names take little time and memory") {
            val movies = List(5_000) { movie ->
                val names = List(20) { "The Wanted Movie $movie Under Its Name $it" }
                IndexedTitle(MetadataId("movie$movie"), names, "tt${1_000_000 + movie}", movie + 1)
            }
            val names = List(1_000) { "The.Wanted.Movie.$it.Under.Its.Name.3.2024.1080p.WEB-DL.x264-GROUP" }
            val runtime = Runtime.getRuntime()

            fun countUsedBytes(): Long {
                repeat(3) { System.gc() }
                return runtime.totalMemory() - runtime.freeMemory()
            }
            val before = countUsedBytes()
            val large: WantedIndex
            val buildTime = measureTime { large = WantedIndex(movies) }
            val usedBytes = countUsedBytes() - before
            val findTime = measureTime {
                names.forEachIndexed { index, name -> large.find(name) shouldContainExactlyInAnyOrder listOf("movie$index") }
            }
            println("Index of 5,000 movies: $buildTime and ${usedBytes / 1_000_000} MB, 1,000 releases: $findTime")
            buildTime shouldBeLessThan 5.seconds
            findTime shouldBeLessThan 5.seconds
            usedBytes shouldBeLessThan 100_000_000
        }
    })
