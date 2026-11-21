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
import anystream.models.MediaMarkerType.CREDITS
import anystream.models.MediaMarkerType.INTRO
import anystream.models.MediaMarkerType.RECAP
import anystream.service.stream.MediaInfo
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private val INTRO_LENGTH = 10.seconds..150.seconds
private const val LATEST_INTRO = 0.4
private const val EARLIEST_CREDITS = 0.6

/** Parts of the story that are named after what is next to them, like "Post-credits scene". */
private val STORY = words("scenes?|cold|teaser|(post|mid|after|before)\\W*(the\\W+)?credits?")

/** Tried in this order, as opening credits are no credits. The short names are too common inside of others. */
private val NAMES = listOf(
    INTRO to words("intro|opening|title sequence|main titles?"),
    INTRO to abbreviation("op"),
    RECAP to words("recap|previously"),
    CREDITS to words("credits|ending|outro"),
    CREDITS to abbreviation("ed"),
)

/** Also next to digits and underscores, like in "Intro_1". */
private fun words(pattern: String) = Regex("(?<!\\p{L})($pattern)(?!\\p{L})", RegexOption.IGNORE_CASE)

private fun abbreviation(name: String) = Regex("^\\W*$name\\W*\\d*\\W*$", RegexOption.IGNORE_CASE)

/** All [chapters] when there are several, and what can be skipped judging by their names. */
internal fun createMarkers(
    chapters: List<MediaInfo.Chapter>,
    runtime: Duration,
): List<MediaMarker> {
    val names = if (chapters.size < 2) emptyList() else chapters.map { it.toMarker(MediaMarkerType.CHAPTER) }
    val parts = chapters.mapNotNull { chapter -> chapter.findType(runtime)?.let(chapter::toMarker) }
    return (names + parts).sortedBy { it.start }
}

private fun MediaInfo.Chapter.toMarker(type: MediaMarkerType) = MediaMarker(type, start, end, title)

private fun MediaInfo.Chapter.findType(runtime: Duration): MediaMarkerType? {
    if (title == null || STORY.containsMatchIn(title)) return null
    val type = NAMES.firstOrNull { (_, name) -> name.containsMatchIn(title) }?.first
    return type.takeIf {
        when (it) {
            INTRO -> end - start in INTRO_LENGTH && start <= runtime * LATEST_INTRO
            CREDITS -> start >= runtime * EARLIEST_CREDITS
            else -> true
        }
    }
}
