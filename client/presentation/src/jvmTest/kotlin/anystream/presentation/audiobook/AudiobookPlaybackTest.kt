/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.presentation.audiobook

import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.Audiobook
import anystream.models.api.AudiobookChapter
import anystream.models.api.AudiobookPart
import anystream.models.api.AudiobookProgress
import anystream.models.api.AudiobookResponse
import anystream.presentation.player.SleepTime
import anystream.presentation.player.SleepTimer
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val content = AudiobookResponse(
    book = Audiobook(MetadataId("book"), "Book", listOf("Author"), duration = 120.minutes, addedAt = Instant.fromEpochSeconds(0)),
    parts = listOf(
        AudiobookPart(MediaLinkId("a"), ZERO, 60.minutes),
        AudiobookPart(MediaLinkId("b"), 60.minutes, 60.minutes),
    ),
    chapters = listOf(
        AudiobookChapter("Start", ZERO, 30.minutes),
        AudiobookChapter(null, 30.minutes, 60.minutes),
        AudiobookChapter("End", 90.minutes, 30.minutes),
    ),
)

class AudiobookPlaybackTest :
    FunSpec({
        test("a finished book starts again") {
            val now = Instant.fromEpochSeconds(0)

            fun resume(progress: AudiobookProgress?) = content.copy(book = content.book.copy(progress = progress)).resumePosition(now)
            resume(null) shouldBe ZERO
            resume(AudiobookProgress(70.minutes, now)) shouldBe 70.minutes
            // After a break it goes back a little, also into the file before.
            resume(AudiobookProgress(60.minutes, now - 1.hours)) shouldBe 60.minutes - 5.seconds
            resume(AudiobookProgress(119.minutes, now, isFinished = true)) shouldBe ZERO
        }

        test("the files are played one after the other") {
            val queue = content.toQueue(0)
            queue.current.run { listOf(title, artist, mediaLinkId) } shouldBe listOf("Book", "Author", MediaLinkId("a"))
            queue.next?.current?.mediaLinkId shouldBe MediaLinkId("b")
            content.toQueue(1).next shouldBe null
        }

        test("going back starts the chapter again, or the one before at its start") {
            content.nextChapterStart(10.minutes) shouldBe 30.minutes
            content.nextChapterStart(100.minutes) shouldBe null
            content.previousChapterStart(40.minutes) shouldBe 30.minutes
            content.previousChapterStart(30.minutes + 1.seconds) shouldBe ZERO
            content.previousChapterStart(1.seconds) shouldBe ZERO
            content.chapterTitle(1) shouldBe "Chapter 2"
        }

        test("the speed changes in steps from half to three times") {
            generateSequence(1f) { it.nextAudiobookSpeed(isFaster = true) }.map { it.speedLabel }.toList().run {
                take(4) shouldBe listOf("1×", "1.1×", "1.2×", "1.3×")
                last() shouldBe "3×"
            }
            generateSequence(1f) { it.nextAudiobookSpeed(isFaster = false) }.last() shouldBe 0.5f
            1.25f.speedLabel shouldBe "1.25×"
        }

        test("the player pauses at the end of the chapter, also when the user moved to another one") {
            var sleeps = 0
            val timer = SleepTimer(CoroutineScope(Dispatchers.Unconfined)) { sleeps += 1 }
            val sleep = ChapterSleep(timer)
            sleep.update(content, 29.minutes)
            sleep.update(content, 31.minutes)
            sleeps shouldBe 0

            timer.choose(SleepTime.END)
            sleep.update(content, 40.minutes)
            sleep.onSeek()
            sleep.update(content, 10.minutes)
            sleep.update(content, 29.minutes)
            sleeps shouldBe 0
            sleep.update(content, 30.minutes)
            sleeps shouldBe 1
            timer.state.value shouldBe null
            sleep.update(content, 91.minutes)
            sleeps shouldBe 1
        }
    })
