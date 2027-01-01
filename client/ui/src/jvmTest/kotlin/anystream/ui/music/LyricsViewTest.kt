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
package anystream.ui.music

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import anystream.models.Lyrics
import anystream.models.LyricsLine
import anystream.presentation.music.LyricsState
import anystream.ui.ScreenFixture
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds

class LyricsViewTest :
    FunSpec({
        fun ScreenFixture.selectedLine() =
            nodes
                .single { it.config.getOrNull(SemanticsProperties.Selected) == true }
                .config[SemanticsProperties.Text]
                .single()
                .text

        test("the current line stays visible, and touching one jumps there") {
            val lyrics = Lyrics(List(100) { LyricsLine("Line $it", (it * 5).seconds) })
            val position = mutableStateOf(ZERO)
            val seeks = mutableListOf<Duration>()
            val fixture = ScreenFixture(isTelevision = false, hasTabs = false) {
                LyricsView(LyricsState.Loaded(lyrics), progress = { position.value }, onSeek = { seeks += it })
            }
            fixture.use { screen ->
                screen.selectedLine() shouldBe "Line 0"
                screen.names shouldNotContain "Line 60"
                position.value = 302.seconds
                screen.advance(2.seconds)
                screen.selectedLine() shouldBe "Line 60"
                screen.click("Line 61")
                seeks shouldContainExactly listOf(305.seconds)
            }
        }

        test("TV opens at the current verse and returns to the top before the first line") {
            val lyrics = Lyrics(List(100) { LyricsLine("Line $it", (it + 1).seconds) })
            val position = mutableStateOf(80.seconds)
            ScreenFixture(isTelevision = true, hasTabs = false) {
                LyricsView(LyricsState.Loaded(lyrics), progress = { position.value }, onSeek = {})
            }.use { screen ->
                screen.advance(1.seconds)
                screen.selectedLine() shouldBe "Line 79"
                position.value = ZERO
                screen.advance(1.seconds)
                screen.names shouldContain "Line 0"
                screen.nodes.count { it.config.getOrNull(SemanticsProperties.Selected) == true } shouldBe 0
            }
        }

        test("lines without a time are only read") {
            val lyrics = Lyrics(listOf(LyricsLine("One"), LyricsLine(""), LyricsLine("Two")))
            ScreenFixture(isTelevision = false, hasTabs = false) {
                LyricsView(LyricsState.Loaded(lyrics), progress = { ZERO }, onSeek = {})
            }.use { screen ->
                screen.names shouldContain "Two"
                screen.nodes.count { SemanticsActions.OnClick in it.config } shouldBe 0
            }
        }

        test("a remote control reaches all lines without a time") {
            val lyrics = Lyrics(List(100) { LyricsLine("Line $it") })
            ScreenFixture(isTelevision = true, hasTabs = false) {
                LyricsView(LyricsState.Loaded(lyrics), progress = { ZERO }, onSeek = {})
            }.use { screen ->
                screen.names shouldNotContain "Line 30"
                screen.press(Key.DirectionDown, times = 32)
                screen.names shouldContain "Line 30"
            }
        }

        test("a missing text is explained") {
            ScreenFixture(isTelevision = false, hasTabs = false) {
                LyricsView(LyricsState.Loaded(Lyrics()), progress = { ZERO }, onSeek = {})
            }.use { it.names shouldContain "This track has no lyrics." }
        }
    })
