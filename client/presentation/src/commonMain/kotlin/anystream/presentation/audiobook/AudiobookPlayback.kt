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

import anystream.models.api.AudiobookResponse
import anystream.models.api.MAX_AUDIOBOOK_SPEED
import anystream.models.api.MIN_AUDIOBOOK_SPEED
import anystream.models.api.MusicTrack
import anystream.models.rewindAfterBreak
import anystream.presentation.music.MusicQueue
import anystream.presentation.player.SleepTime
import anystream.presentation.player.SleepTimer
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

val AUDIOBOOK_SKIP = 30.seconds

private const val SPEED_STEP = 0.1f

/** Later, going back starts the current chapter again. */
private val RESTART_POSITION = 3.seconds

/** Where the user goes on, a finished book starts again. */
fun AudiobookResponse.resumePosition(now: Instant = Clock.System.now()): Duration =
    book.progress?.takeUnless { it.isFinished }?.run { rewindAfterBreak(position, updatedAt, now) } ?: ZERO

/** The files as tracks, so that the player for music plays them one after the other. */
fun AudiobookResponse.toQueue(partIndex: Int): MusicQueue =
    MusicQueue.of(
        parts.map { part ->
            MusicTrack(
                id = book.id,
                title = book.title,
                artist = book.authorNames,
                albumId = book.id,
                album = book.series.orEmpty(),
                duration = part.duration,
                mediaLinkId = part.mediaLinkId,
                coverId = book.coverId,
            )
        },
        partIndex,
    )

fun AudiobookResponse.chapterTitle(index: Int): String = chapters[index].title?.ifBlank { null } ?: "Chapter ${index + 1}"

/** Null in the last chapter, and when there are no chapters. */
fun AudiobookResponse.nextChapterStart(position: Duration): Duration? = chapters.getOrNull(chapterAt(position) + 1)?.start

fun AudiobookResponse.previousChapterStart(position: Duration): Duration {
    val index = chapterAt(position)
    val start = chapters.getOrNull(index)?.start ?: return ZERO
    return if (position - start < RESTART_POSITION) chapters.getOrNull(index - 1)?.start ?: start else start
}

/** One step faster or slower, null at the end of the range. */
fun Float.nextAudiobookSpeed(isFaster: Boolean): Float? {
    // Adding up steps would end with speeds like 1.3000001.
    val tenths = (this / SPEED_STEP).roundToInt() + if (isFaster) 1 else -1
    return (tenths / 10f).takeIf { it in MIN_AUDIOBOOK_SPEED..MAX_AUDIOBOOK_SPEED }
}

/** Like "1.2×". */
val Float.speedLabel: String
    get() {
        val hundredths = (this * 100).roundToInt()
        val fraction = (hundredths % 100).toString().padStart(2, '0').trimEnd('0')
        return if (fraction.isEmpty()) "${hundredths / 100}×" else "${hundredths / 100}.$fraction×"
    }

val SleepTime.audiobookLabel: String get() = if (this == SleepTime.END) "End of chapter" else label

/** Pauses a book at the end of the chapter in which the user chose it. */
class ChapterSleep(
    private val timer: SleepTimer,
) {
    private var chapter: Int? = null

    /** Has to be called for every new position. */
    fun update(
        book: AudiobookResponse,
        position: Duration,
    ) {
        if (timer.state.value?.time != SleepTime.END) {
            chapter = null
            return
        }
        val current = book.chapterAt(position)
        val chosen = chapter ?: current
        chapter = chosen
        if (current == chosen) return
        chapter = null
        timer.onEnded()
    }

    /** Where the book pauses, null when that is the end of a file or not decided. */
    fun findEnd(
        book: AudiobookResponse,
        position: Duration,
    ): Duration? = if (timer.state.value?.time == SleepTime.END) book.nextChapterStart(position) else null

    /** The user moved to another chapter, whose end counts now. */
    fun onSeek() {
        chapter = null
    }
}
