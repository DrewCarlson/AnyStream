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
package anystream.service.stream.markers

import anystream.models.MediaMarker
import anystream.models.MediaMarkerType
import anystream.models.MediaMarkerType.CHAPTER
import anystream.models.MediaMarkerType.CREDITS
import anystream.models.MediaMarkerType.INTRO
import anystream.models.MediaMarkerType.RECAP
import anystream.service.stream.MediaInfo.Chapter
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

class ChapterMarkersTest :
    FunSpec({
        fun findType(
            title: String?,
            start: Duration,
            length: Duration = 90.seconds,
        ): MediaMarkerType? = createMarkers(listOf(Chapter(start, start + length, title)), 40.minutes).singleOrNull()?.type

        test("names of what can be skipped") {
            val early = mapOf(
                INTRO to listOf(
                    *arrayOf("Intro", "INTRO", "intro 1", "Intro_01", "Opening", "Opening Credits", "Main Title", "Main Titles"),
                    *arrayOf("Title Sequence", "OP", "op", "OP 2", "OP1", "[OP]", "Part 1: Intro"),
                ),
                RECAP to listOf("Recap", "Previously", "Previously on Lost", "Season recap"),
                null to listOf(
                    *arrayOf("Introduction", "Opening Scene", "Cold Opening", "Cold Open", "Chapter 1", "", "Reopening", "The OP cake"),
                    *arrayOf("Scene 1", "Stop", null),
                ),
            )
            val late = mapOf(
                CREDITS to listOf("Credits", "End Credits", "closing credits", "Ending", "Outro", "ED", "ED1", "Ending 2"),
                null to listOf(
                    *arrayOf("Post-credits scene", "Post-Credits", "Mid credits", "After the credits", "Credit scene", "Ed meets Al"),
                    *arrayOf("Bending", "Red", "Preview", "Opening Credits"),
                ),
            )
            listOf(1.minutes to early, 35.minutes to late).forEach { (start, names) ->
                names.forEach { (type, titles) ->
                    titles.forEach { withClue(it) { findType(it, start) shouldBe type } }
                }
            }
        }

        test("a name of any length is judged quickly") {
            measureTime { findType("op" + "-".repeat(100_000) + "x", 1.minutes) shouldBe null } shouldBeLessThan 2.seconds
        }

        test("intros and credits have to be where they usually are") {
            findType("Intro", 0.minutes, 9.seconds) shouldBe null
            findType("Intro", 0.minutes, 10.seconds) shouldBe INTRO
            findType("Intro", 0.minutes, 150.seconds) shouldBe INTRO
            findType("Intro", 0.minutes, 151.seconds) shouldBe null
            findType("Intro", 16.minutes) shouldBe INTRO
            findType("Intro", 17.minutes) shouldBe null
            findType("Credits", 23.minutes) shouldBe null
            findType("Credits", 24.minutes) shouldBe CREDITS
        }

        test("a recap is short and before the story") {
            findType("Recap", 0.minutes, 2.seconds) shouldBe RECAP
            findType("Previously on", 0.minutes, 5.minutes) shouldBe RECAP
            findType("Season Recap", 0.minutes, 5.minutes + 1.seconds) shouldBe null
            findType("Season Recap", 0.minutes, 40.minutes) shouldBe null
            findType("Recap", 16.minutes) shouldBe RECAP
            // The summary of a lesson.
            findType("Recap", 35.minutes, 5.minutes) shouldBe null
        }

        test("chapters are only listed when there are several") {
            createMarkers(emptyList(), 40.minutes).shouldBeEmpty()
            createMarkers(listOf(Chapter(0.minutes, 40.minutes, "All")), 40.minutes).shouldBeEmpty()

            val chapters = listOf(
                Chapter(0.minutes, 1.minutes, "Opening"),
                Chapter(1.minutes, 38.minutes),
                Chapter(38.minutes, 40.minutes, "Credits"),
            )
            createMarkers(chapters, 40.minutes) shouldBe listOf(
                MediaMarker(CHAPTER, 0.minutes, 1.minutes, "Opening"),
                MediaMarker(INTRO, 0.minutes, 1.minutes, "Opening"),
                MediaMarker(CHAPTER, 1.minutes, 38.minutes),
                MediaMarker(CHAPTER, 38.minutes, 40.minutes, "Credits"),
                MediaMarker(CREDITS, 38.minutes, 40.minutes, "Credits"),
            )
        }

        test("what was detected is only used without a named chapter") {
            val opening = listOf(Chapter(1.minutes, 2.minutes, "Opening"))
            val intro = MediaMarker(INTRO, 3.minutes, 4.minutes)
            val credits = MediaMarker(CREDITS, 38.minutes, 40.minutes)
            createMarkers(opening, 40.minutes, listOf(credits, intro)) shouldBe
                listOf(MediaMarker(INTRO, 1.minutes, 2.minutes, "Opening"), credits)
            createMarkers(emptyList(), 40.minutes, listOf(credits, intro)) shouldBe listOf(intro, credits)
        }
    })
