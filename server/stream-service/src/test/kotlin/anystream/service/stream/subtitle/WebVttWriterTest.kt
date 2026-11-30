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
import io.kotest.matchers.shouldBe
import java.util.Locale
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class WebVttWriterTest :
    FunSpec({
        val cues = listOf(
            SubtitleCue(ZERO, 1_500.milliseconds, "<i>Hi</i> &amp; bye", "line:0"),
            SubtitleCue(1.hours + 2.minutes + 3_004.milliseconds, 100.hours, "Two\nlines --&gt; here"),
        )

        test("cues are written in any locale") {
            val default = Locale.getDefault()
            try {
                Locale.setDefault(Locale.forLanguageTag("ar-EG-u-nu-arab"))
                writeWebVtt(cues) shouldBe
                    """
                    WEBVTT

                    00:00:00.000 --> 00:00:01.500 line:0
                    <i>Hi</i> &amp; bye

                    01:02:03.004 --> 100:00:00.000
                    Two
                    lines --&gt; here

                    """.trimIndent()
            } finally {
                Locale.setDefault(default)
            }
        }

        test("what is written can be read again") {
            parseWebVtt(writeWebVtt(cues)) shouldBe cues
            parseWebVtt(writeWebVtt(cues, timestampOffset = 1.seconds)) shouldBe cues
            parseWebVtt(writeWebVtt(emptyList())) shouldBe emptyList()
            val subRip = parseSubRip("1\n00:00:01,000 --> 00:00:02,000\n{\\an8}a --> b <b>c\n\n\nd</b>\n")
            parseWebVtt(writeWebVtt(subRip)) shouldBe subRip
        }

        test("a segment tells the time of the video it belongs to") {
            writeWebVtt(emptyList(), 1_400.milliseconds) shouldBe "WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:126000,LOCAL:00:00:00.000\n"
            writeWebVtt(emptyList(), ZERO) shouldBe "WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:0,LOCAL:00:00:00.000\n"
        }
    })
