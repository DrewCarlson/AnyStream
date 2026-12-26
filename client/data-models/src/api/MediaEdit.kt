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
package anystream.models.api

import anystream.models.ImageType
import anystream.models.MediaType
import kotlinx.serialization.Serializable

/** What can be edited of a title. */
@Serializable
enum class MediaField(
    val maxLength: Int,
) {
    TITLE(300),
    SORT_TITLE(300),
    ORIGINAL_TITLE(300),
    TAGLINE(500),
    OVERVIEW(10_000),

    /** Like `2004-10-08`. */
    RELEASE_DATE(10),
    CONTENT_RATING(20),

    /** Names with commas between them, or with semicolons when a name has a comma itself. */
    AUTHORS(1_000),
    NARRATORS(1_000),
    SERIES(300),

    /** Like `2` or `2.5`. */
    SERIES_NUMBER(10),
    YEAR(4),
    PUBLISHER(300),
    LANGUAGE(50),
    ISBN(20),

    /** Names like in [AUTHORS]. */
    GENRES(1_000),

    /** Of an album or a track. */
    ARTIST(300),
    DISC_NUMBER(3),
    TRACK_NUMBER(4),
    ;

    companion object {
        fun of(type: MediaType): List<MediaField> =
            when (type) {
                MediaType.MOVIE, MediaType.TV_SHOW -> {
                    listOf(TITLE, SORT_TITLE, ORIGINAL_TITLE, TAGLINE, OVERVIEW, RELEASE_DATE, CONTENT_RATING)
                }

                MediaType.TV_SEASON, MediaType.TV_EPISODE -> {
                    listOf(TITLE, OVERVIEW, RELEASE_DATE)
                }

                MediaType.BOOK -> {
                    listOf(TITLE, SORT_TITLE, AUTHORS, SERIES, SERIES_NUMBER, OVERVIEW, GENRES, YEAR, PUBLISHER, LANGUAGE, ISBN)
                }

                MediaType.AUDIOBOOK -> {
                    of(MediaType.BOOK).toMutableList().apply { add(indexOf(AUTHORS) + 1, NARRATORS) }
                }

                MediaType.MUSIC_ARTIST -> {
                    listOf(TITLE, SORT_TITLE, OVERVIEW)
                }

                MediaType.MUSIC_ALBUM -> {
                    listOf(TITLE, SORT_TITLE, ARTIST, YEAR, GENRES, OVERVIEW)
                }

                MediaType.MUSIC_TRACK -> {
                    listOf(TITLE, ARTIST, DISC_NUMBER, TRACK_NUMBER)
                }
            }
    }
}

@Serializable
data class EditedField(
    val value: String? = null,
    /** Whether a user entered the [value], which updates leave alone. */
    val isLocked: Boolean = false,
    /** What a locked field gets back when it is unlocked. */
    val original: String? = null,
)

@Serializable
data class MediaEditResponse(
    val fields: Map<MediaField, EditedField>,
)

/** The fields to change. Null unlocks a field, an empty text leaves it empty. */
@Serializable
data class MediaEditBody(
    val fields: Map<MediaField, String?>,
)

@Serializable
enum class ImageOrigin {
    /** From the metadata provider. */
    PROVIDER,

    /** Next to or inside of the files. */
    LOCAL,
    UPLOAD,
}

/** A picture that a title can have. */
@Serializable
data class ImageOption(
    val type: ImageType,
    val origin: ImageOrigin,
    /** Null when the server didn't load it yet. */
    val id: String? = null,
    /** Where the provider has it. Starts with [LOCAL_IMAGE_PREFIX] when it is next to the files. */
    val url: String? = null,
    /** A smaller version of the one at the [url]. */
    val thumbnailUrl: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    /** An ISO 639 code, null when it has no text or nobody knows. */
    val language: String? = null,
    /** Has to be shown with the picture. */
    val credit: String? = null,
    /** Whether it is the one that is shown. */
    val isShown: Boolean = false,
)

@Serializable
data class ImageOptionsResponse(
    /** What the title can have a picture for. */
    val types: List<ImageType>,
    val options: List<ImageOption>,
    /** The types whose picture was chosen by a user. */
    val chosenTypes: Set<ImageType> = emptySet(),
    /** False when the provider didn't answer. */
    val isComplete: Boolean = true,
)

/** Choose a picture by its [ImageOption.id], or one that isn't loaded yet by its [ImageOption.url]. */
@Serializable
data class ChooseImageBody(
    val id: String? = null,
    val url: String? = null,
)

/** The rest of such an [ImageOption.url] is the key of a file, which only means something for the server. */
const val LOCAL_IMAGE_PREFIX = "file:"

/** The largest picture that can be uploaded. */
const val MAX_IMAGE_BYTES = 20 * 1024 * 1024
