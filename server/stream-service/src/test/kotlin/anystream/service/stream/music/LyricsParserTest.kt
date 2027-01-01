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
package anystream.service.stream.music

import anystream.models.Lyrics
import anystream.models.LyricsLine
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class LyricsParserTest :
    FunSpec({
        test("lines are sorted by all of their times") {
            val lyrics = parseLyrics(
                """
                [ar:Artist]
                [ti: Title ]

                [00:12.5]First
                [01:02:030] [00:20.04]Chorus
                [00:15]
                without a time
                """.trimIndent(),
            )
            lyrics.isSynchronized shouldBe true
            lyrics.lines shouldBe listOf(
                LyricsLine("First", 12.5.seconds),
                LyricsLine("", 15.seconds),
                LyricsLine("Chorus", 20.seconds + 40.milliseconds),
                LyricsLine("Chorus", 1.minutes + 2.seconds + 30.milliseconds),
            )
            lyrics.findLine(1.seconds) shouldBe null
            lyrics.findLine(12.5.seconds) shouldBe 0
            lyrics.findLine(1.minutes) shouldBe 2
            lyrics.findLine(9.minutes) shouldBe 3
        }

        test("an offset moves all lines, but not before the start") {
            parseLyrics("[offset:+500]\n[00:00.10]a\n[00:02.00]b").lines.map { it.start } shouldBe listOf(ZERO, 1.5.seconds)
            parseLyrics("[offset: -500]\n[00:01.00]a\n[00:02.00]b").lines.map { it.start } shouldBe listOf(1.5.seconds, 2.5.seconds)
        }

        test("a file can't make the server and players work for long") {
            parseLyrics("\n".repeat(900_000)) shouldBe Lyrics()
            val lyrics = parseLyrics("[00:01.00]".repeat(100_000) + "a\n" + "[00:02.00][00:03.00]b\n".repeat(50_000))
            lyrics.lines.size shouldBe 5_000
            parseLyrics("a".repeat(900_000))
                .lines
                .single()
                .text.length shouldBe 1_000
        }

        test("the times of words are left out") {
            parseLyrics("[00:01.00]<00:01.00> One <00:01.50>two\r\n[00:03.00]three").lines.map { it.text } shouldBe
                listOf("One two", "three")
        }

        test("the first timed word supplies a missing line time without overriding an explicit one") {
            val lyrics = parseLyrics("[offset:+100]\n<00:01.250>One<00:01.60> two\n[00:03]<00:03.50>Three")
            lyrics.lines shouldBe listOf(LyricsLine("One two", 1150.milliseconds), LyricsLine("Three", 2900.milliseconds))
        }

        test("text without times keeps its verses") {
            val lyrics = parseLyrics("\n[Chorus: Artist]\nOne\n\n Two \n\n")
            lyrics.isSynchronized shouldBe false
            lyrics.lines.map { it.text } shouldBe listOf("[Chorus: Artist]", "One", "", "Two")
            lyrics.findLine(1.seconds) shouldBe null
            parseLyrics(" \n[ar:Artist]") shouldBe Lyrics()
        }

        test("the same time everywhere is none") {
            parseLyrics("[00:00.00]One\n[00:00.00]Two") shouldBe Lyrics(listOf(LyricsLine("One"), LyricsLine("Two")))
        }

        test("the tags of all formats are known") {
            val tags = mapOf("lyrics-eng" to "[00:01.00]One", "unsyncedlyrics" to "Two", "title" to "Three")
            findTaggedLyrics(tags).map { lyrics -> lyrics.lines.single().text } shouldBe listOf("One", "Two")
        }
    })
