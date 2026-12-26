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
package anystream.models

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/** Unknown names are read as [TITLE], so that older servers and apps keep working. */
@Serializable(with = LibrarySortSerializer::class)
enum class LibrarySort {
    TITLE,
    ADDED,
    RELEASED,
    RATING,

    /** Only for movies. */
    RUNTIME,

    /** What the user thinks, see [LibraryFilters.hasCollections]. */
    MY_RATING,

    /** When the user last watched something of a movie or show, or read a book, see [LibraryFilters.hasMoreFilters]. */
    LAST_WATCHED,

    /** Only for shows, by their newest episode. */
    EPISODE_ADDED,

    /** Only for albums and books, whose author it is. */
    ARTIST,
}

internal object LibrarySortSerializer : KSerializer<LibrarySort> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("anystream.models.LibrarySort", PrimitiveKind.STRING)

    override fun serialize(
        encoder: Encoder,
        value: LibrarySort,
    ) = encoder.encodeString(value.name)

    override fun deserialize(decoder: Decoder): LibrarySort {
        val name = decoder.decodeString()
        return LibrarySort.entries.firstOrNull { it.name == name } ?: LibrarySort.TITLE
    }
}

/**
 * Which titles of a library to list and in which order, sent as query parameters with the same names. The filters of
 * smart collections are stored like this.
 */
@Serializable
data class LibraryQuery(
    val sort: LibrarySort = LibrarySort.TITLE,
    /** Null for the usual direction: titles from A to Z, everything else from the highest. */
    val descending: Boolean? = null,
    val genre: TagId? = null,
    /** The first year of a decade. */
    val decade: Int? = null,
    val contentRating: String? = null,
    val watched: Boolean? = null,
    /** The lowest public rating in percent. */
    val minRating: Int? = null,
    /** Of one of the files. */
    val resolution: VideoResolution? = null,
    /** How many days ago a title was added at most. */
    val addedWithin: Int? = null,
    /** Movies that were stopped in the middle, and shows of which only a part was watched. */
    val isStarted: Boolean? = null,
    /** Of one of the files, the same one as for [resolution]. */
    val isHdr: Boolean? = null,
    /** The ISO 639-2/T code of an audio track in one of the files, or of the text of a book. */
    val audioLanguage: String? = null,
)

/** It is quicker to scroll through fewer titles than to look for a letter. */
const val MIN_LETTER_TITLES = 60

/** The choices that lead to at least one title in a library. */
@Serializable
data class LibraryFilters(
    val genres: List<Genre> = emptyList(),
    val decades: List<Int> = emptyList(),
    val contentRatings: List<String> = emptyList(),
    /** For [LibraryQuery.minRating], like the next two only known to newer servers. */
    val minRatings: List<Int> = emptyList(),
    val resolutions: List<VideoResolution> = emptyList(),
    /** For [LibraryQuery.addedWithin]. */
    val addedWithin: List<Int> = emptyList(),
    /** Whether the server knows collections and personal ratings, only the ratings for books. */
    val hasCollections: Boolean = false,
    /** Whether one of the files is in HDR. */
    val hasHdr: Boolean = false,
    /** For [LibraryQuery.audioLanguage], sorted by their names. */
    val audioLanguages: List<String> = emptyList(),
    /** Whether the server knows [LibraryQuery.isStarted], [LibrarySort.LAST_WATCHED] and [LibrarySort.EPISODE_ADDED]. */
    val hasMoreFilters: Boolean = false,
)
