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
package anystream.models.api

import anystream.models.LibraryId
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import kotlinx.serialization.Serializable
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Instant

const val MIN_AUDIOBOOK_SPEED = 0.5f
const val MAX_AUDIOBOOK_SPEED = 3f

@Serializable
data class Audiobook(
    val id: MetadataId,
    val title: String,
    val authors: List<String> = emptyList(),
    val narrators: List<String> = emptyList(),
    val series: String? = null,
    /** The number in the series, such as 2 or 2.5. */
    val seriesPart: String? = null,
    val year: Int? = null,
    val duration: Duration = ZERO,
    /** The id of the image, null when there is none. */
    val coverId: MetadataId? = null,
    val addedAt: Instant,
    /** Of the user who asked, null when they haven't started it. */
    val progress: AudiobookProgress? = null,
)

@Serializable
data class AudiobookProgress(
    /** In the whole book. */
    val position: Duration,
    val updatedAt: Instant,
    val isFinished: Boolean = false,
)

/** One of the files of a book, which are played one after the other. */
@Serializable
data class AudiobookPart(
    val mediaLinkId: MediaLinkId,
    /** In the whole book. */
    val start: Duration,
    val duration: Duration,
)

@Serializable
data class AudiobookChapter(
    /** Null when there is no name for it. */
    val title: String? = null,
    /** In the whole book. */
    val start: Duration,
    val duration: Duration,
)

@Serializable
data class AudiobooksResponse(
    val books: List<Audiobook>,
)

@Serializable
data class AudiobookResponse(
    val book: Audiobook,
    val parts: List<AudiobookPart>,
    /** Empty when nothing is known about them. */
    val chapters: List<AudiobookChapter> = emptyList(),
    val overview: String? = null,
    val genres: List<String> = emptyList(),
    /** How fast the user listens to this book. */
    val speed: Float = 1f,
    val libraryId: LibraryId? = null,
    /** From the internet, empty when nothing was looked up or found. */
    val aboutAuthors: List<BookAuthor> = emptyList(),
    /** The page of the book there. */
    val detailsUrl: String? = null,
) {
    /** The index of the part at a [position] in the book. */
    fun partAt(position: Duration): Int = parts.indexOfLast { it.start <= position }.coerceAtLeast(0)

    /** The index of the chapter at a [position] in the book, -1 when it isn't known. */
    fun chapterAt(position: Duration): Int = chapters.indexOfLast { it.start <= position }
}

/** What the user changes about their use of a book, null for what stays as it is. */
@Serializable
data class AudiobookStateBody(
    /** From [MIN_AUDIOBOOK_SPEED] to [MAX_AUDIOBOOK_SPEED]. */
    val speed: Float? = null,
    /** False starts the book from the beginning. */
    val isFinished: Boolean? = null,
)
