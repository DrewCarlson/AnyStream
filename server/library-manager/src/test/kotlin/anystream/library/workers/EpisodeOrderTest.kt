/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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

import anystream.media.file.TvFileNameParser
import anystream.media.file.episodeTitle
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Clock
import kotlin.time.Instant

class EpisodeOrderTest :
    FunSpec({
        val parser = TvFileNameParser()
        val now = Clock.System.now()

        /** The titles of each season, from its first number on. */
        fun show(vararg seasons: Pair<Int, List<String?>>): List<Metadata> =
            seasons.flatMap { (season, titles) ->
                titles.mapIndexed { index, title ->
                    Metadata(
                        id = MetadataId("$season-${index + 1}"),
                        title = title,
                        index = index + 1,
                        parentIndex = season,
                        mediaKind = MediaKind.TV,
                        mediaType = MediaType.TV_EPISODE,
                        createdAt = now,
                        updatedAt = now,
                    )
                }
            }

        fun file(name: String): NamedEpisode {
            val episode = parser.parseFile(name)!!
            return NamedEpisode("/tv/Show/$name.mkv", "Season ${episode.seasonNumber}", episode, parser.episodeTitle(name))
        }

        /** Like `1x01 1x02?`, with "-" for files without an episode. */
        fun List<Metadata>.solve(vararg names: String): String {
            val files = names.map(::file)
            val order = EpisodeOrder(files, this, listOf("Show"))
            return files.joinToString(" ") { file ->
                val found = order[file] ?: return@joinToString "-"
                found.episodes.joinToString("+") { "${it.parentIndex}x${it.index.toString().padStart(2, '0')}" } +
                    if (found.isCertain) "" else "?"
            }
        }

        val onePiece = show(
            1 to listOf(
                "I'm Luffy! The Man Who's Gonna Be King of the Pirates!",
                "Enter the Great Swordsman! Pirate Hunter Roronoa Zoro!",
                "Morgan versus Luffy! Who's the Mysterious Pretty Girl?",
                "Luffy's Past! Enter Red-Haired Shanks!",
                "A Terrifying Mysterious Power! Captain Buggy, the Clown Pirate!",
                "Desperate Situation! Beast Tamer Mohji vs. Luffy!",
            ),
        )

        test("the title is read from the name of a file") {
            mapOf(
                "Show - S01E02 - The Trial [Bluray-1080p][x265]" to "The Trial",
                "Show.S01E02.The.Trial.1080p.WEB-DL.x264-GRP" to "The Trial",
                "Show - S01E02-E03 - The Trial (1-2) {edition-Uncut}" to "The Trial (1-2)",
                "Show - S01E02 (1080p)" to null,
                "S01E02" to null,
            ).forEach { (name, title) -> parser.episodeTitle(name) shouldBe title }
        }

        test("numbers with the same or no title are right") {
            val episodes = show(1 to listOf("One Way", "Two Ways", "Three Ways", null))
            episodes.solve("S01E01 - One Way", "S01E02", "S01E03 - Something Else", "S01E04 - Another") shouldBe "1x01 1x02 1x03 1x04"
            episodes.solve("S01E05") shouldBe "-"
        }

        test("titles tell the episodes of other seasons") {
            onePiece.solve(
                "S02E01 - Morgan versus Luffy! Who's the Mysterious Pretty Girl!",
                "S02E02 - Luffys Past! Enter Red Haired Shanks",
                "S02E04 - Desperate Situation! Beast Tamer Mohji vs Luffy",
            ) shouldBe "1x03 1x04 1x06"
        }

        test("files between known ones are counted, also when their title was translated differently") {
            onePiece.solve(
                "S02E01 - Morgan versus Luffy! Who's the Mysterious Pretty Girl?",
                "S02E02 - Luffy's Past! Enter Red-Haired Shanks!",
                "S02E03 - Fear! The Strange Power of Buggy",
                "S02E04 - Desperate Situation! Beast Tamer Mohji vs. Luffy!",
            ) shouldBe "1x03 1x04 1x05 1x06"
        }

        test("nothing is counted when the files around have different distances") {
            val episodes = show(1 to listOf("Alpha Bird", "Bravo Cat", "Charlie Dog", "Delta Fish", "Echo Goose"))
            episodes.solve("S02E01 - Alpha Bird", "S02E02 - Unknown Words", "S02E03 - Echo Goose") shouldBe "1x01 - 1x05"
        }

        test("a title wins over its number when the others show another order") {
            val episodes = show(1 to listOf("Alpha Bird", "Bravo Cat", "Charlie Dog", "Delta Fish", "Echo Goose"))
            episodes.solve("S01E01 - Bravo Cat", "S01E02 - Charlie Dog", "S01E03 - Delta Fish", "S01E04") shouldBe "1x02 1x03 1x04 1x05?"
            // Two that are swapped.
            episodes.solve("S01E01 - Alpha Bird", "S01E02 - Charlie Dog", "S01E03 - Bravo Cat", "S01E04 - Delta Fish") shouldBe
                "1x01 1x03 1x02 1x04"
            // A single one can also have a wrong title.
            episodes.solve("S01E01 - Alpha Bird", "S01E02 - Bravo Cat", "S01E03 - Echo Goose") shouldBe "1x01 1x02 1x03?"
        }

        test("an episode behind the last one of a season isn't one of the next season") {
            val episodes = show(1 to listOf("Alpha Bird", "Bravo Cat", "Charlie Dog"), 2 to listOf("Echo Goose", "Foxtrot Hen"))
            val names = arrayOf("S01E01 - Alpha Bird", "S01E02 - Bravo Cat", "S01E03 - Charlie Dog")
            episodes.solve(*names, "S01E04 - Delta Fish") shouldBe "1x01 1x02 1x03 -"
            episodes.solve(*names, "S01E04") shouldBe "1x01 1x02 1x03 -"
            // Neither with other numbers.
            episodes.solve("S03E11 - Alpha Bird", "S03E12 - Bravo Cat", "S03E13 - Charlie Dog", "S03E14 - Delta Fish") shouldBe
                "1x01 1x02 1x03 -"
        }

        test("a number is uncertain when those of the other files were wrong") {
            val episodes = show(1 to listOf("Alpha Bird", "Bravo Cat", "Charlie Dog", "Delta Fish", "Echo Goose", "Foxtrot Hen"))
            episodes.solve(
                "S01E01 - Charlie Dog",
                "S01E02 - Alpha Bird",
                "S01E03 - Echo Goose",
                "S01E04 - Bravo Cat",
                "S01E06 - Kathy Greenwood",
            ) shouldBe "1x03 1x01 1x05 1x02 1x06?"
        }

        test("nothing is certain when the files have the titles of another show") {
            val episodes = show(1 to listOf("Alpha Bird", "Bravo Cat", "Charlie Dog", "Delta Fish", "Echo Goose"))
            val names = listOf("Night Wolf", "Full Moon", "River Bend", "Stone Wall", "Iron Gate").withIndex().map { (index, title) ->
                "S01E0${index + 1} - $title"
            }
            episodes.solve(*names.toTypedArray()) shouldBe "1x01? 1x02? 1x03? 1x04? 1x05?"

            fun isContradicted(vararg names: String) = EpisodeOrder(names.map(::file), episodes).isShowContradicted
            isContradicted(*names.toTypedArray()) shouldBe true
            isContradicted("S02E01 - Night Wolf", "S02E02 - Full Moon") shouldBe true
            isContradicted("S01E01 - Alpha Bird", "S01E02 - Bravo Cat", "S02E01 - Night Wolf") shouldBe false
            isContradicted("S02E01", "S02E02") shouldBe false
        }

        test("titles that several episodes or files have tell nothing") {
            val episodes = show(1 to listOf("Recap", "Alpha Bird", "Recap"), 2 to listOf("Bravo Cat"))
            episodes.solve("S03E01 - Recap") shouldBe "-"
            episodes.solve("S03E01 - Bravo Cat", "S03E02 - Bravo Cat") shouldBe "- -"
            show(1 to listOf("Episode 1", "TBA")).solve("S02E01 - Episode 1", "S02E02 - TBA") shouldBe "- -"
        }

        test("one file can have two episodes") {
            val episodes = show(1 to listOf("The Trial (1)", "The Trial (2)", "Alpha Bird", "Bravo Cat"))
            episodes.solve("S02E01 - The Trial (1-2)", "S02E02 - Alpha Bird + Bravo Cat") shouldBe "1x01+1x02 1x03+1x04"
            episodes.solve("S01E01-E02 - The Trial") shouldBe "1x01+1x02"
        }

        test("two episodes in a file can be a single one of the show, which could also lack the other one") {
            val episodes = show(1 to listOf("Alpha Bird", "The Finale"))
            episodes.solve("S01E02-E03 - The Finale") shouldBe "1x02"
            episodes.solve("S01E02-E03 - The Finale and More") shouldBe "1x02?"
            episodes.solve("S01E02-E03") shouldBe "1x02?"
            val double = file("S01E02-E03 - The Finale")
            val single = file("S01E01 - Alpha Bird")
            val order = EpisodeOrder(listOf(double, single), episodes)
            order[double]?.canBeOutdated shouldBe true
            order[single]?.canBeOutdated shouldBe false
        }

        test("specials are only found among specials") {
            val episodes = show(0 to listOf("Making Of", "Christmas Party"), 1 to listOf("Alpha Bird", "Pilot Light"))
            episodes.solve("S00E07 - Christmas Party") shouldBe "0x02"
            episodes.solve("S00E07 - Alpha Bird") shouldBe "-"
            episodes.solve("S02E01 - Making Of") shouldBe "-"
            // Their numbers are different everywhere.
            episodes.solve("S00E01 - Something Else") shouldBe "0x01?"
            episodes.solve("S00E01") shouldBe "0x01"
        }

        test("the numbers of a season can go on from the one before") {
            val episodes = show(1 to listOf("A1", "A2")) +
                show(2 to listOf(null, null, null)).map { it.copy(index = it.index!! + 2) }
            episodes.solve("S02E01", "S02E02") shouldBe "2x03? 2x04?"
        }

        test("a season with nothing in common can be another show") {
            val titles = List(6) { "Known Title ${'A' + it}" }
            val known = titles.mapIndexed { index, title -> "S01E0${index + 1} - $title" }
            val others = listOf("Initiation", "Ultimatum", "Kid Stuff", "Dark Heart", "Clash", "Flashpoint")
                .mapIndexed { index, title -> "S03E0${index + 1} - $title" }
            val files = (known + others).map(::file)
            val order = EpisodeOrder(files, show(1 to titles, 3 to List(6) { "Different ${'A' + it}" }))
            files.map(order::isForeign) shouldBe List(6) { false } + List(6) { true }
            files.map(order::isConfirmed).take(6) shouldBe List(6) { true }
        }

        test("seasons that are named by their year are found by when the episodes were shown") {
            val titles = listOf("Alaska Special", "James Bond Special (1)", "Lead Balloon", "Airplane on a Conveyor Belt")
            val dates = listOf("2007-12-05", "2008-01-16", "2008-01-23", "2008-01-30")
            val episodes = show(6 to titles).mapIndexed { index, episode ->
                episode.copy(firstAvailableAt = Instant.parse("${dates[index]}T00:00:00Z"))
            }
            episodes.solve(
                "S2008E01 - James Bond Special - Part 1",
                "S2008E02 - Lead Balloon",
                "S2008E03 - Airplane on a Conveyor Belt",
            ) shouldBe
                "6x02 6x03 6x04"
        }

        test("titles that only count can't contradict the show") {
            val names = listOf("The Beginning", "First Fight", "Under the Sea", "Hunters", "Woolies")
                .mapIndexed { index, title -> "S01E0${index + 1} - $title" }
                .toTypedArray()
            show(1 to listOf("I", "II", "III", "IV", "V")).solve(*names) shouldBe "1x01 1x02 1x03 1x04 1x05"
            show(1 to listOf("Red", "Green", "Blue", "White", "Black")).solve(*names) shouldBe "1x01? 1x02? 1x03? 1x04? 1x05?"
        }

        test("the titles of its episodes confirm a show") {
            fun isConfirmed(vararg names: String) = EpisodeOrder(names.map(::file), onePiece, listOf("Show")).isShowConfirmed
            val past = "S01E04 - Luffy's Past! Enter Red-Haired Shanks!"
            isConfirmed(past, "S01E06 - Desperate Situation! Beast Tamer Mohji vs Luffy") shouldBe true
            isConfirmed(past) shouldBe true
            isConfirmed(past, "S01E01 - Other", "S01E02 - Different") shouldBe false
            isConfirmed("S01E01", "S01E02") shouldBe false
            EpisodeOrder(listOf(file("S01E01 - Pilot")), show(1 to listOf("Pilot")), emptyList()).isShowConfirmed shouldBe false
        }

        test("a long show is solved quickly") {
            val words = listOf("Red", "Blue", "Night", "Storm", "River", "Castle", "Dragon", "Silent", "Golden") +
                listOf("Broken", "Winter", "Shadow")

            fun title(number: Int) = "${words[number % 12]} ${words[number / 12 % 12]} of the ${words[number / 144]} Kingdom"
            val episodes = show(1 to List(1200) { title(it) })
            val names = List(1200) { "S${it / 50 + 2}E${(it % 50 + 1).toString().padStart(2, '0')} - ${title(it)}" }
            val files = names.map(::file)
            val order = EpisodeOrder(files, episodes)
            files.withIndex().all { (index, file) -> order[file]?.episodes?.single()?.index == index + 1 } shouldBe true
        }
    })
