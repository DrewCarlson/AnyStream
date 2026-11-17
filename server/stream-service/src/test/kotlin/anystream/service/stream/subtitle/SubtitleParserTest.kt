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
package anystream.service.stream.subtitle

import anystream.models.SubtitleCue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

class SubtitleParserTest :
    FunSpec({
        test("SubRip is converted to WebVTT markup") {
            val content = "1\r\n00:00:01,000 --> 00:00:02,5\r\n<I>Hi</I> & <font color=\"red\">you</font>\r\n<3\r\n\r\n" +
                "2\r\n01:00:03,000 --> 01:00:04,000\r\n{\\an8}{\\i1}Top\r\n"
            parseSubRip(content) shouldBe listOf(
                SubtitleCue(1.seconds, 2_500.milliseconds, "<i>Hi</i> &amp; you\n&lt;3"),
                SubtitleCue(1.hours + 3.seconds, 1.hours + 4.seconds, "Top", "line:0"),
            )
        }

        test("damaged SubRip files keep their text") {
            val content = "\uFEFF00:00:05,000 --> 00:00:06,000\nSecond\n\n7\n\nstill second\n" +
                "3\n00:00:01,000 --> 00:00:02,000\nFirst\n4\n00:00:09,000 --> 00:00:08,000\nBackwards\n" +
                "5\n00:00:10,000 --> 00:00:11,000\n\n"
            parseSubRip(content) shouldBe listOf(
                SubtitleCue(1.seconds, 2.seconds, "First"),
                SubtitleCue(5.seconds, 6.seconds, "Second\n7\nstill second"),
            )
            parseSubRip("not a subtitle").shouldBeEmpty()
        }

        test("ASS keeps styles and top alignment, but no drawings") {
            fun parse(text: String) = parseAss("[Events]\nDialogue: 0,0:00:01.00,1:00:02.50,Default,,0,0,0,,$text\n").singleOrNull()

            parse("One, {\\i1\\b1}two{\\i0} three{\\r}\\Nfour") shouldBe
                SubtitleCue(1.seconds, 1.hours + 2_500.milliseconds, "One, <b><i>two</i></b><b> three</b>\nfour")
            parse("I <3 you & me{comment}\\N\\Nafter\\hblank")?.text shouldBe "I &lt;3 you &amp; me\nafter blank"
            parse("{\\an8\\pos(1,2)}Top")?.settings shouldBe "line:0"
            parse("{\\a6}Top")?.settings shouldBe "line:0"
            parse("{\\an2\\alpha&H80&}Bottom")?.settings shouldBe ""
            parse("{\\pos(1,2)\\p1}m 0 0 l 100 0 100 100{\\p0}") shouldBe null
            parse("{\\p2}m 0 0{\\p0}Sign{\\pbo5}s")?.text shouldBe "Signs"
        }

        test("ASS fields are read in the order of the file") {
            val content = "[V4+ Styles]\r\nFormat: Name, Fontname\r\nStyle: Default,Arial\r\n[Events]\r\n" +
                "Format: Start, End, Text\r\nDialogue: 0:00:03.00,0:00:04.00,Second, really\r\n" +
                "Comment: 0:00:01.00,0:00:02.00,Hidden\r\nDialogue: 0:00:01.00,0:00:02.00,First\r\nDialogue: broken\r\n"
            parseAss(content) shouldBe listOf(
                SubtitleCue(1.seconds, 2.seconds, "First"),
                SubtitleCue(3.seconds, 4.seconds, "Second, really"),
            )
        }

        test("WebVTT keeps cue settings and drops everything else") {
            val content = "WEBVTT - title\n\nSTYLE\n::cue { color: red }\n\nNOTE a comment\n\nid\n" +
                "00:01.000 --> 00:02.000 line:0 align:start\n<b>One</b>\nTwo\n\nNOTE end\n"
            parseWebVtt(content) shouldBe
                listOf(SubtitleCue(1.seconds, 2.seconds, "<b>One</b>\nTwo", "line:0 align:start"))
        }

        test("the charset is found by mark, content or language") {
            decodeSubtitle("žluť".toByteArray()) shouldBe "žluť"
            decodeSubtitle(byteArrayOf(-1, -2) + "Ü".toByteArray(Charsets.UTF_16LE)) shouldBe "Ü"
            decodeSubtitle("café".toByteArray(charset("windows-1252"))) shouldBe "café"
            decodeSubtitle("Привет".toByteArray(charset("windows-1251")), "rus") shouldBe "Привет"
            decodeSubtitle("žluť".toByteArray(charset("windows-1250")), "ces") shouldBe "žluť"
        }

        test("a few damaged bytes don't change the charset") {
            val damaged = "Привет, как дела?".toByteArray() + 0xFF.toByte()
            decodeSubtitle(damaged, "rus") shouldBe "Привет, как дела?\uFFFD"
        }

        test("signs made of several events are one cue") {
            fun event(
                start: String,
                end: String,
                text: String,
            ) = "Dialogue: 0,0:00:$start,0:00:$end,Default,,0,0,0,,$text"
            val content = listOf(
                event("01.00", "02.00", "Sign"),
                event("01.00", "02.00", """{\blur3}Sign"""),
                event("01.50", "03.00", "Dialogue"),
                event("02.00", "04.00", "Sign"),
                event("08.00", "09.00", "Sign"),
            ).joinToString("\n")
            parseAss(content).map { Triple(it.start, it.end, it.text) } shouldBe listOf(
                Triple(1.seconds, 4.seconds, "Sign"),
                Triple(1.5.seconds, 3.seconds, "Dialogue"),
                Triple(8.seconds, 9.seconds, "Sign"),
            )
        }

        test("damaged files are read in a short time") {
            val timing = "00:00:01.000 --> 00:00:02.000\n"
            val time = measureTime {
                parseWebVtt("WEBVTT\n\n" + timing.repeat(20_000)).shouldBeEmpty()
                listOf("{\\a7", "<font", "{\\i1", "<").forEach { tag ->
                    parseSubRip(timing + tag.repeat(100_000)).shouldBeEmpty()
                    parseAss("Dialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,," + tag.repeat(100_000)).shouldBeEmpty()
                }
            }
            time shouldBeLessThan 5.seconds
        }
    })
