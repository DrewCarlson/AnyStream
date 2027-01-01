/*
 * AnyStream
 * Copyright (C) 2027 AnyStream Maintainers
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
package anystream.service.livetv

import anystream.models.api.ChannelBlock
import anystream.models.api.ChannelCatalog
import anystream.models.api.ChannelDefinition
import anystream.models.api.TvChannel
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import java.time.Instant

class ChannelScheduleTest :
    FunSpec({
        val a = Program("a", "A", "a", "One", 30 * MINUTE, false, tmdb = 61222)
        val b = a.copy(file = "b", itemId = "b", tmdb = 60625)
        val c = a.copy(file = "c", itemId = "c", titleId = "C", tmdb = 0, networks = setOf(42, 56))
        val library = listOf(a, b, c)
        val definition = ChannelDefinition(name = "TV", include = listOf("A", "C"))

        test("audience signals and secondary network associations match without title lists") {
            val bundled = checkNotNull(javaClass.getResource("/channel-templates.json")).readText()
            val catalog = Json.decodeFromString<ChannelCatalog>(bundled)
            val adult = catalog.templates.single { it.name == "Adult Animation" }
            val animation = setOf("Animation")

            fun animated(
                keyword: String,
                age: Int?,
            ) = a.copy(
                tmdb = null,
                facets = titleFacets(mapOf("keyword:$keyword" to keyword), animation, 2021, false, age),
            )
            animated("adult animation", null).matches(adult) shouldBe true
            animated("adult comedy", 18).matches(adult) shouldBe true
            animated("adult comedy", 10).matches(adult) shouldBe false
            animated("family", 18).matches(adult) shouldBe false
            a.matches(adult) shouldBe false
            val show = c.copy(facets = mapOf("network:42" to "First", "network:56" to "Cartoon Network"))
            val suggestions = discoverChannels(catalog, listOf(show, show.copy(file = "another")))
            val network = suggestions.keys.single { it.name == "Cartoon Network" }
            suggestions[network] shouldBe 1
            library.filter { it.matches(network) } shouldBe listOf(c)
            ChannelSchedule(definition.copy(exclude = setOf("file:a")), library).matches shouldBe listOf(b, c)
        }

        test("relationships count distinct titles and generate stable branding and intersection rules") {
            val traits = mapOf("actor:1" to "Sam", "studio:1" to "Studio", "language:ja" to "Japanese", "franchise:1" to "Series")
            val items = (1..3).map { index ->
                a.copy(titleId = index.toString(), facets = titleFacets(traits, setOf("Comedy"), 1992, false, null))
            }
            val catalog = ChannelCatalog(1, emptyList())
            val first = discoverChannels(catalog, items)
            first shouldBe discoverChannels(catalog, items.reversed())
            first.keys.all { rule -> rule.initials.isNotEmpty() && items.all { it.matches(rule) } } shouldBe true
            first.keys.map { it.name }.containsAll(
                listOf("Starring Sam", "Studio", "Series", "1990s Comedy", "Japanese Comedy"),
            ) shouldBe true
            val comedy = first.keys.single { it.name == "1990s Comedy" }
            a.copy(facets = titleFacets(traits, setOf("Comedy"), 2001, false, null)).matches(comedy) shouldBe false
            discoverChannels(catalog, List(5) { items.first() }).keys.none { it.category == "People" } shouldBe true
        }

        fun ChannelSchedule.files(
            minutes: Int,
            rotation: Rotation = Rotation(),
        ) = plan(rotation, 0, minutes * MINUTE).map { it.file }

        fun movie(
            id: String,
            minutes: Int = 30,
        ) = Program(id, id, id, id, minutes * MINUTE, true)

        fun episode(
            number: Int,
            minutes: Int = 30,
        ) = Program("e$number", "Show", "e$number", "Show", minutes * MINUTE, false, "S1 E$number", 1, number)

        test("series turn survives a restart and intervals exclude the next start") {
            val planner = ChannelSchedule(definition, library)
            val first = planner.plan(Rotation(), 0, 60 * MINUTE)
            val second = planner.plan(planner.replay(Rotation(), first), 60 * MINUTE, 120 * MINUTE)
            (first + second).map { it.file } shouldBe listOf("a", "c", "b", "c")
            val channel = TvChannel("x", "TV")
            val entry = first.first().airing(channel, a, 1)
            entry.id shouldBe "x:0:a"
            first
                .first()
                .airing(channel, null, 1)
                .id shouldBe "x:0"
            (0L in entry) shouldBe true
            (entry.end in entry) shouldBe false
        }

        test("the airings alone tell how every order goes on") {
            val shows = (1..7).map { episode(it, minutes = 20 + it) } + listOf(a, b, c)
            val programs = shows + (1..5).map { movie("m$it", minutes = 70 + 10 * it) } + movie("one", 2) + movie("two", 3)
            for (order in listOf("Rotate", "Shuffle", "In order", "Marathon")) {
                val config = ChannelDefinition(
                    id = "channel",
                    name = "TV",
                    include = listOf("Show", "A", "m1", "m2", "m3", "m4", "m5"),
                    order = order,
                    turns = 2,
                    movieEvery = 3,
                    cooldownMinutes = 90,
                    blocks = listOf(ChannelBlock(600, minutes = 90, titles = listOf("C", "e2")), ChannelBlock(900, exact = false)),
                    filler = listOf("one", "two"),
                    bumpers = listOf("two", "one"),
                )
                val planner = ChannelSchedule(config, programs)
                val week = planner.plan(Rotation(), 0, 7 * DAY)
                week.zipWithNext().all { (left, right) -> left.end == right.start } shouldBe true
                for (index in listOf(1, 20, 50)) {
                    val rotation = planner.replay(Rotation(), week.take(index))
                    planner.plan(rotation, week[index].start, 7 * DAY, week[index - 1]) shouldBe week.drop(index)
                }
            }
        }

        test("repeat delays release without waiting a week") {
            ChannelSchedule(definition.copy(cooldownMinutes = 30), listOf(a)).files(90) shouldBe listOf("a", null, "a")
        }

        test("added and deleted files don't make a show jump") {
            val config = ChannelDefinition(name = "TV", include = listOf("Show"))
            val old = ChannelSchedule(config, listOf(episode(1), episode(3), episode(4)))
            val aired = old.plan(Rotation(), 0, 120 * MINUTE)
            aired.map { it.file } shouldBe listOf("e1", "e3", "e4", "e1")
            val more = ChannelSchedule(config, (1..4).map { episode(it) })
            val next = more.plan(more.replay(Rotation(), aired), 120 * MINUTE, 180 * MINUTE)
            next.map { it.file } shouldBe listOf("e2", "e3")

            val without = ChannelSchedule(config, listOf(episode(1), episode(4)))
            without.files(30, without.replay(Rotation(), aired.take(2))) shouldBe listOf("e4")
            without.files(30, old.replay(Rotation(), aired.take(2))) shouldBe listOf("e4")
        }

        test("a new file doesn't change the order of a shuffled channel") {
            val config = ChannelDefinition(id = "x", name = "TV", include = (1..11).map { "m$it" }, order = "Shuffle")
            val movies = (1..10).map { movie("m$it") }
            val files = ChannelSchedule(config, movies).files(50 * 30)
            files.take(10).toSet().size shouldBe 10
            files.zipWithNext().none { (left, right) -> left == right } shouldBe true
            ChannelSchedule(config, movies + movie("m11")).files(11 * 30) - "m11" shouldBe files.take(10)
        }

        test("a movie that doesn't fit comes as soon as there is time, without repeating others") {
            val block = ChannelBlock(120, minutes = 60, titles = listOf("C"))
            val config = ChannelDefinition(name = "TV", include = listOf("long", "s1", "s2"), blocks = listOf(block))
            val programs = listOf(movie("long", 180), movie("s1", 90), movie("s2", 90), c)
            ChannelSchedule(config, programs).files(600) shouldBe listOf("s1", null, "c", "c", "long", "s2", "long")
        }

        test("what is longer than every block is left out and named") {
            val block = ChannelBlock(0, minutes = 120, titles = listOf("e1", "long", "e2"))
            val config = ChannelDefinition(name = "TV", order = "In order", continuous = false, blocks = listOf(block))
            val planner = ChannelSchedule(config, listOf(episode(1, 45), episode(2, 45), movie("long", 130)))
            planner.omitted shouldBe listOf("long")
            planner.files(3 * 1440).filterNotNull() shouldBe listOf("e1", "e2", "e1", "e2", "e1", "e2")
        }

        test("what is too long for one block waits for a longer one without stopping the channel") {
            val weekdays = ChannelBlock(0, days = (1..5).toSet(), minutes = 120, titles = listOf("Show"))
            val blocks = listOf(weekdays, weekdays.copy(days = setOf(6), minutes = 240))
            val config = ChannelDefinition(name = "TV", continuous = false, blocks = blocks)
            val programs = listOf(episode(1, 45), episode(2, 130), episode(3, 45))
            for (order in listOf("Rotate", "In order", "Marathon")) {
                // From a Thursday to a Monday.
                val planner = ChannelSchedule(config.copy(order = order), programs)
                planner.omitted shouldBe emptyList()
                planner.files(5 * 1440).filterNotNull() shouldBe listOf("e1", "e3", "e1", "e3", "e2", "e1", "e3", "e1")
            }
        }

        test("a dated block that is over is no time for a long title") {
            val daily = ChannelBlock(0, minutes = 120, titles = listOf("Show"))
            val blocks = listOf(daily, daily.copy(date = "1969-12-20", minutes = 240))
            val config = ChannelDefinition(name = "TV", continuous = false, blocks = blocks)
            val programs = listOf(episode(1, 45), episode(2, 130), episode(3, 45))
            for (order in listOf("Rotate", "Marathon")) {
                val planner = ChannelSchedule(config.copy(order = order), programs)
                planner.omitted shouldBe listOf("Show · S1 E2")
                planner.files(2 * 1440).filterNotNull() shouldBe listOf("e1", "e3", "e1", "e3")
            }
        }

        test("a file that is too long for a block doesn't replace the ones that fit") {
            val block = ChannelBlock(0, minutes = 120, titles = listOf("Show", "m"))
            val config = ChannelDefinition(name = "TV", order = "Marathon", continuous = false, blocks = listOf(block))
            val double = episode(1, 130).copy(file = "double", also = listOf("e2"))
            val episodes = ChannelSchedule(config, listOf(double, episode(1, 65), episode(2, 65)))
            episodes.omitted shouldBe emptyList()
            episodes.files(2 * 1440).filterNotNull() shouldBe listOf("e1", "e2")
            val versions = ChannelSchedule(config, listOf(movie("m", 130).copy(file = "long"), movie("m", 115)))
            versions.omitted shouldBe emptyList()
            versions.files(1440).filterNotNull() shouldBe listOf("m")
        }

        test("a block goes on with its shows when its titles change") {
            fun schedule(vararg titles: String): ChannelSchedule {
                val block = ChannelBlock(0, minutes = 60, titles = titles.toList())
                val config = ChannelDefinition(name = "TV", continuous = false, blocks = listOf(block))
                return ChannelSchedule(config, (1..5).map { episode(it) } + c)
            }
            val old = schedule("Show")
            val more = schedule("Show", "C")
            val rotation = more.takeOver(old.replay(Rotation(), old.plan(Rotation(), 0, 60 * MINUTE)), old)
            more.files(60, rotation) shouldBe listOf("c", "e3")
            old.files(60, old.takeOver(rotation, more)) shouldBe listOf("e3", "e4")
        }

        test("the time between blocks goes on after it was turned off for a while") {
            val block = ChannelBlock(600, minutes = 60, titles = listOf("C"))
            val config = ChannelDefinition(name = "TV", include = listOf("Show"), blocks = listOf(block))
            val programs = (1..5).map { episode(it) } + c
            val on = ChannelSchedule(config, programs)
            val off = ChannelSchedule(config.copy(continuous = false), programs)
            val before = off.takeOver(on.replay(Rotation(), on.plan(Rotation(), 0, 60 * MINUTE)), on)
            val after = off.replay(before, off.plan(before, 60 * MINUTE, DAY))
            on.plan(on.takeOver(after, off), DAY, DAY + 30 * MINUTE).map { it.file } shouldBe listOf("e3")
        }

        test("removing what is on doesn't skip the next title") {
            val config = ChannelDefinition(name = "TV", include = listOf("alpha", "zed", "mike", "delta"))
            val programs = config.include.map { movie(it) }
            for (order in listOf("In order", "Marathon")) {
                val old = ChannelSchedule(config.copy(order = order), programs)
                val aired = old.plan(Rotation(), 0, 60 * MINUTE)
                aired.map { it.file } shouldBe listOf("alpha", "zed")

                fun remove(
                    title: String,
                    count: Int,
                ): List<String?> {
                    val planner = ChannelSchedule(config.copy(order = order, include = config.include - title), programs)
                    return planner.files(60, planner.takeOver(old.replay(Rotation(), aired.take(count)), old))
                }
                remove("zed", 2) shouldBe listOf("mike", "delta")
                remove("alpha", 1) shouldBe listOf("zed", "mike")
            }
        }

        test("another order goes on after what was on last") {
            val config = ChannelDefinition(name = "TV", include = listOf("Show"))
            val programs = (1..5).map { episode(it) }
            val turns = ChannelSchedule(config, programs)
            for (order in listOf("In order", "Marathon")) {
                val whole = ChannelSchedule(config.copy(order = order), programs)
                whole.files(60, whole.takeOver(turns.replay(Rotation(), turns.plan(Rotation(), 0, 60 * MINUTE)), turns)) shouldBe
                    listOf("e3", "e4")
                turns.files(60, turns.takeOver(whole.replay(Rotation(), whole.plan(Rotation(), 0, 60 * MINUTE)), whole)) shouldBe
                    listOf("e3", "e4")
            }
        }

        test("a single episode isn't repeated while something else is there") {
            val single = Program("new", "New", "new", "New", 30 * MINUTE, false, "S1 E1", 1, 1)
            val config = ChannelDefinition(name = "TV", include = listOf("New", "Show"), turns = 3)
            val files = ChannelSchedule(config, (1..5).map { episode(it) } + single).files(180)
            files shouldBe listOf("new", "e1", "e2", "e3", "new", "e4")
            ChannelSchedule(config, listOf(single)).files(60) shouldBe listOf("new", "new")
        }

        test("in order follows the chosen titles and marathon plays one title after the other") {
            val config = ChannelDefinition(name = "TV", include = listOf("e2", "m", "e1"))
            val programs = listOf(episode(1), episode(2), movie("m"))
            ChannelSchedule(config.copy(order = "In order"), programs).files(120) shouldBe listOf("e2", "m", "e1", "e2")
            ChannelSchedule(config.copy(order = "Marathon"), programs).files(120) shouldBe listOf("e1", "e2", "m", "e1")
        }

        test("a block doesn't move the order of the time around it") {
            val config = ChannelDefinition(
                name = "TV",
                order = "In order",
                include = listOf("Show"),
                blocks = listOf(ChannelBlock(60, minutes = 60, titles = listOf("e4", "e5"))),
            )
            ChannelSchedule(config, (1..5).map { episode(it) }).files(180) shouldBe listOf("e1", "e2", "e4", "e5", "e3", "e4")
        }

        test("exact starts use fillers in turns") {
            val channel = definition.copy(
                blocks = listOf(ChannelBlock(80, minutes = 30, titles = listOf("C"))),
                include = listOf("A"),
                filler = listOf("one", "two"),
            )
            val planner = ChannelSchedule(channel, library + movie("one", 10) + movie("two", 10))
            planner.files["one"] shouldBe movie("one", 10)
            planner.files(110) shouldBe listOf("a", "b", "one", "two", "c")
        }

        test("bumpers take turns and never move an exact block or its program") {
            val channel = definition.copy(
                blocks = listOf(ChannelBlock(60, minutes = 30, titles = listOf("C"))),
                include = listOf("A"),
                bumpers = listOf("one", "two"),
            )
            val planner = ChannelSchedule(channel, library + movie("one", 5) + movie("two", 5))
            planner.files(130) shouldBe listOf("a", "b", "c", "one", "a", "two")
        }

        test("a block that starts late has time for a program of its length") {
            val block = ChannelBlock(60, minutes = 60, exact = false, titles = listOf("m"))
            val config = ChannelDefinition(name = "TV", include = listOf("Show"), blocks = listOf(block))
            val planner = ChannelSchedule(config, listOf(episode(1, 50), episode(2, 50), movie("m", 60)))
            planner.files(160) shouldBe listOf("e1", "e2", "m")
        }

        test("a file with several episodes counts for all of them") {
            val double = episode(1).copy(file = "double", also = listOf("e2"))
            val config = ChannelDefinition(name = "TV", include = listOf("Show"))
            val programs = listOf(episode(1), double, episode(2), episode(3))
            ChannelSchedule(config, programs).matches shouldBe listOf(double, episode(3))
            ChannelSchedule(config.copy(include = listOf("e2")), listOf(double)).matches shouldBe listOf(double)
            ChannelSchedule(config.copy(exclude = setOf("e2")), programs - episode(1)).matches shouldBe listOf(episode(3))
        }

        test("nonexistent local times move forward and a repeated hour airs once") {
            fun checkDay(
                day: String,
                minute: Int,
                expected: String,
            ) {
                val start = Instant.parse(day + "T04:00:00Z").toEpochMilli()
                val blocks = listOf(ChannelBlock(minute, minutes = 30))
                val config = definition.copy(zone = "America/New_York", continuous = false, blocks = blocks)
                val slots = ChannelSchedule(config, library).plan(Rotation(), start, start + 6 * 60 * MINUTE)
                slots.single { it.file != null }.start shouldBe Instant.parse(day + "T" + expected + ":00Z").toEpochMilli()
            }
            checkDay("2026-03-08", 150, "07:00")
            checkDay("2026-11-01", 90, "05:30")
        }

        test("a time change shortens the earlier of two adjacent blocks") {
            val blocks = listOf(ChannelBlock(22 * 60, minutes = 360), ChannelBlock(4 * 60, minutes = 18 * 60))
            val config = definition.copy(zone = "America/New_York", blocks = blocks).also { it.validate() }
            val start = Instant.parse("2027-03-13T12:00:00Z").toEpochMilli()
            val slots = ChannelSchedule(config, library).plan(Rotation(), start, start + 2 * DAY)
            slots.zipWithNext().all { (left, right) -> left.end == right.start } shouldBe true
            slots.count { it.start == Instant.parse("2027-03-14T08:00:00Z").toEpochMilli() } shouldBe 1
        }

        test("adjacent blocks have no gap when an hour is repeated") {
            val blocks = listOf(ChannelBlock(0, minutes = 180), ChannelBlock(180, minutes = 21 * 60))
            val config = definition.copy(zone = "Europe/Berlin", continuous = false, blocks = blocks).also { it.validate() }
            val start = Instant.parse("2027-10-30T22:00:00Z").toEpochMilli()
            val slots = ChannelSchedule(config, library).plan(Rotation(), start, start + 25 * 60 * MINUTE)
            slots.all { it.file != null } shouldBe true
        }

        test("a block that a skipped hour moves doesn't replace the next one") {
            val blocks = listOf(ChannelBlock(180, minutes = 60), ChannelBlock(150, minutes = 30))
            val start = Instant.parse("2027-03-28T00:00:00Z").toEpochMilli()
            for (list in listOf(blocks, blocks.reversed())) {
                val config = definition.copy(zone = "Europe/Berlin", continuous = false, blocks = list).also { it.validate() }
                val slots = ChannelSchedule(config, library).plan(Rotation(), start, start + 180 * MINUTE)
                slots.filter { it.file != null }.map { (it.start - start) / MINUTE } shouldBe listOf(60L, 90L)
            }
        }

        test("a dated block only replaces the blocks that it overlaps") {
            val blocks = listOf(8, 14, 20).map { ChannelBlock(it * 60, minutes = 30) } +
                ChannelBlock(20 * 60 + 15, date = "2027-01-06", minutes = 30)
            val config = definition.copy(continuous = false, blocks = blocks).also { it.validate() }
            val start = Instant.parse("2027-01-06T00:00:00Z").toEpochMilli()
            val slots = ChannelSchedule(config, library).plan(Rotation(), start, start + DAY)
            slots.filter { it.file != null }.map { (it.start - start) / MINUTE } shouldBe listOf(480L, 840L, 1215L)
        }

        test("conflicts and limits are refused with the reason") {
            fun reason(vararg blocks: ChannelBlock) =
                shouldThrow<RefusedChannel> { definition.copy(blocks = blocks.toList()).validate() }.message
            val late = ChannelBlock(23 * 60, minutes = 180)
            reason(late, ChannelBlock(60)) shouldBe "The blocks at 23:00 and 01:00 overlap."
            reason(late.copy(days = setOf(7)), ChannelBlock(30, days = setOf(1))) shouldBe "The blocks at 23:00 and 00:30 overlap."
            reason(ChannelBlock(60, date = "2028-05-01"), ChannelBlock(90, date = "2028-05-01")) shouldBe
                "The blocks on 2028-05-01 at 01:00 and on 2028-05-01 at 01:30 overlap."
            reason(ChannelBlock(60, days = emptySet())) shouldBe "Choose the days of the block at 01:00."
            shouldThrow<RefusedChannel> { definition.copy(zone = "New York").validate() }
            shouldThrow<RefusedChannel> { definition.copy(filler = List(5001) { "$it" }).validate() }
            shouldThrow<RefusedChannel> { definition.copy(continuous = false).validate() }
            definition.copy(blocks = listOf(late, ChannelBlock(60, date = "2028-05-01"))).validate()
        }

        test("reminders follow their program until it's over") {
            val upcoming = listOf(Slot(50, 150, "a", "a", ""), Slot(500, 600, "b", "b", ""), Slot(900, 950, "a", "a", ""))

            fun follow(id: String) = followReminders("x", setOf(id), upcoming, 100).singleOrNull()
            follow("x:500:b") shouldBe "x:500:b"
            follow("x:50:a") shouldBe "x:50:a"
            follow("x:450:b") shouldBe "x:500:b"
            follow("x:850:a") shouldBe "x:900:a"
            follow("x:20:b") shouldBe null
            follow("x:700:gone") shouldBe "x:700:gone"
        }
    })
