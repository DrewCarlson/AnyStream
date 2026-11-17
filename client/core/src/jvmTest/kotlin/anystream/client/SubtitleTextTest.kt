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
package anystream.client

import anystream.models.SubtitleCue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.seconds

class SubtitleTextTest :
    FunSpec({
        fun cue(
            text: String,
            settings: String = "",
        ) = SubtitleCue(1.seconds, 2.seconds, text, settings)

        test("styles are kept and other tags are dropped") {
            cue("One <i>two <b>three</b></i>\n<c.yellow>four</c> <v Bob>&lt;five&gt; &amp;lt;").toSpans() shouldBe listOf(
                SubtitleSpan("One "),
                SubtitleSpan("two ", isItalic = true),
                SubtitleSpan("three", isItalic = true, isBold = true),
                SubtitleSpan("\n"),
                SubtitleSpan("four"),
                SubtitleSpan(" "),
                SubtitleSpan("<five> &lt;"),
            )
        }

        test("damaged tags are shown as they are") {
            val text = "<".repeat(20_000) + "i>x"
            cue(text).toSpans() shouldBe listOf(SubtitleSpan("<".repeat(19_999)), SubtitleSpan("x", isItalic = true))
        }

        test("the line decides whether a cue is at the top") {
            mapOf(
                "" to false,
                "line:0" to true,
                "align:start line:10%,start" to true,
                "line:90%" to false,
                "line:-1" to false,
                "line:14" to false,
                "line:auto" to false,
            ).forEach { (settings, isAtTop) -> cue("Text", settings).isAtTop shouldBe isAtTop }
        }
    })
