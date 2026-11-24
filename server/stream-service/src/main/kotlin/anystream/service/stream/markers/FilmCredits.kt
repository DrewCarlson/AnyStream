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
package anystream.service.stream.markers

import java.io.InputStream
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal const val PICTURE_WIDTH = 640
internal const val PICTURE_HEIGHT = 360

private val MIN_LENGTH = 60.seconds

/** How many seconds can be between two texts, and how many of them can show something else than black, like a logo. */
private const val MAX_PAUSE = 30
private const val MAX_INTERRUPTION = 5

/** Of the brightness from 0 to 255. Credits are on real black, while the shadows of most dark scenes are brighter. */
private const val DARK = 12

/** Shares of a picture, long lists of names cover a fourth of it. */
private const val MIN_DARK = 0.7
private const val MAX_BLANK_BRIGHT = 0.0002

/** Of letters, also when they are grey. */
private const val BRIGHT = 40

/**
 * How text differs from lamps, faces and other things in the dark: its rows have many strokes close to each other, and
 * hardly anything else is bright.
 */
private const val MIN_CONTRAST = 32
private const val MAX_STROKE_DISTANCE = 16
private const val MIN_STROKES = 4
private const val MIN_TEXT = 0.7

/**
 * Rows of a line have at least half as many strokes as those around them. There is no empty row between lines that are
 * close to each other, only ascenders and descenders with fewer strokes. They have about the same height.
 */
private const val LINE_DISTANCE = 8
private const val MAX_LINE_HEIGHT = 45
private const val MANY_LINES = 4
private const val MIN_GAPS = 0.25
private const val MAX_HEIGHT_RATIO = 2

/** The share of strokes that continue in the next row, and of those whose neighboring columns have none. */
private const val MAX_CONTINUED = 0.74
private const val MAX_COLUMN_CHANGE = 0.7

/** Text that is only below this is a subtitle, or the first line of credits that scroll. */
private const val SUBTITLE_START = PICTURE_HEIGHT * 2 / 3

/** How much of the credits has to show text where they are not black. */
private const val MIN_TEXT_PICTURES = 0.9

internal enum class PictureContent { TEXT, SUBTITLE, BLANK, OTHER }

/** One second of a video. */
internal class Picture(
    val content: PictureContent,
    /** Whether it isn't the previous one again, as only keyframes are read. */
    val isNew: Boolean,
)

/** Read a picture of [PICTURE_WIDTH] x [PICTURE_HEIGHT] grey pixels for every second. */
internal fun readPictures(video: InputStream): List<Picture> =
    buildList {
        var previous = ByteArray(0)
        while (true) {
            val pixels = video.readNBytes(PICTURE_WIDTH * PICTURE_HEIGHT)
            if (pixels.size < PICTURE_WIDTH * PICTURE_HEIGHT) break
            add(Picture(findContent(pixels), isNew = !pixels.contentEquals(previous)))
            previous = pixels
        }
    }

private fun findContent(pixels: ByteArray): PictureContent {
    val dark = pixels.count { it.toUByte() < DARK.toUInt() }
    if (dark < pixels.size * MIN_DARK) return PictureContent.OTHER
    val strokes = List(PICTURE_HEIGHT) { row -> findStrokes(pixels, row * PICTURE_WIDTH) }
    var bright = 0
    var text = 0
    pixels.forEachIndexed { index, pixel ->
        if (pixel.toUByte() >= BRIGHT.toUInt()) {
            bright++
            if (strokes[index / PICTURE_WIDTH].size >= MIN_STROKES) text++
        }
    }
    return when {
        bright <= pixels.size * MAX_BLANK_BRIGHT -> PictureContent.BLANK
        text >= bright * MIN_TEXT -> findText(strokes)
        else -> PictureContent.OTHER
    }
}

/** The columns of the strokes in the row of [pixels] from [start] on that are close to the previous one. */
private fun findStrokes(
    pixels: ByteArray,
    start: Int,
): List<Int> {
    val strokes = mutableListOf<Int>()
    var isInStroke = false
    // The brightest pixel of a stroke, or the darkest one between two.
    var extreme = 0
    var stroke = Int.MIN_VALUE / 2
    var peak = 0
    for (column in 0 until PICTURE_WIDTH) {
        val pixel = pixels[start + column].toUByte().toInt()
        if (isInStroke) {
            if (pixel > extreme) {
                extreme = pixel
                peak = column
            } else if (extreme - pixel >= MIN_CONTRAST) {
                if (peak - stroke <= MAX_STROKE_DISTANCE) strokes += peak
                stroke = peak
                isInStroke = false
                extreme = pixel
            }
        } else if (pixel - extreme >= MIN_CONTRAST) {
            isInStroke = true
            extreme = pixel
            peak = column
        } else {
            extreme = minOf(extreme, pixel)
        }
    }
    return strokes
}

private fun findText(strokes: List<List<Int>>): PictureContent {
    val lines = findLines(strokes)
    return when {
        !areTextLines(lines) || isPattern(strokes, lines.size) -> PictureContent.OTHER
        lines.first().first >= SUBTITLE_START -> PictureContent.SUBTITLE
        else -> PictureContent.TEXT
    }
}

/** The rows of every line of text. */
private fun findLines(strokes: List<List<Int>>): List<IntRange> {
    val lines = mutableListOf<IntRange>()
    strokes.forEachIndexed { row, columns ->
        val most = strokes.subList(maxOf(row - LINE_DISTANCE, 0), minOf(row + LINE_DISTANCE + 1, strokes.size)).maxOf { it.size }
        if (columns.size < MIN_STROKES || columns.size * 2 < most) return@forEachIndexed
        val last = lines.lastOrNull()
        if (last?.last == row - 1) lines[lines.lastIndex] = last.first..row else lines += row..row
    }
    return lines
}

private fun areTextLines(lines: List<IntRange>): Boolean {
    val highest = lines.maxOfOrNull { it.count() } ?: return false
    if (highest > MAX_LINE_HEIGHT) return false
    if (lines.size < MANY_LINES) return true
    val rows = lines.sumOf { it.count() }
    val height = lines.last().last - lines.first().first + 1
    return rows <= height * (1 - MIN_GAPS) && highest * lines.size <= rows * MAX_HEIGHT_RATIO
}

/** Whether [strokes] are straight or below each other, like fences and the windows of a building, but unlike letters. */
private fun isPattern(
    strokes: List<List<Int>>,
    lines: Int,
): Boolean {
    val total = strokes.sumOf { it.size }
    val continued = strokes.zipWithNext { row, next -> next.count { it in row } }.sum()
    if (continued > total * MAX_CONTINUED) return true
    if (lines < MANY_LINES) return false
    val columns = IntArray(PICTURE_WIDTH)
    strokes.forEach { row -> row.forEach { columns[it]++ } }
    // Every stroke counts twice when its neighboring columns are empty.
    return (1 until PICTURE_WIDTH).sumOf { abs(columns[it] - columns[it - 1]) } > 2 * total * MAX_COLUMN_CHANGE
}

/**
 * Find credits with text on a black background in [pictures] of the end of a film, as seconds from its start.
 * They start and end with text, so that nothing of the film is skipped.
 */
internal fun findCredits(pictures: List<Picture>): ClosedRange<Duration>? {
    val parts = mutableListOf<IntRange>()
    pictures.forEachIndexed { second, picture ->
        if (picture.content != PictureContent.TEXT) return@forEachIndexed
        val last = parts.lastOrNull()
        if (last != null && isPause(pictures.subList(last.last + 1, second))) {
            parts[parts.lastIndex] = last.first..second
        } else {
            parts += second..second
        }
    }
    val credits = parts
        .filter { it.count().seconds >= MIN_LENGTH }
        .filter { part ->
            val texts = part.count { pictures[it].content == PictureContent.TEXT }
            val others = part.count { pictures[it].content == PictureContent.OTHER }
            texts >= (texts + others) * MIN_TEXT_PICTURES
        }.maxByOrNull { it.count() }
        ?: return null
    val isAtEnd = pictures.drop(credits.last + 1).count { it.content != PictureContent.BLANK } <= MAX_INTERRUPTION
    // Something else can follow right after the last keyframe.
    val end = if (isAtEnd) pictures.size else credits.last { pictures[it].isNew } - 1
    return credits.first.seconds..end.seconds
}

private fun isPause(pictures: List<Picture>): Boolean =
    pictures.size <= MAX_PAUSE && pictures.count { it.content == PictureContent.OTHER } <= MAX_INTERRUPTION
