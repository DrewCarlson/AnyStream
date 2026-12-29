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
package anystream.presentation.media

import anystream.models.MetadataId
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MediaRequest
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Complete addresses of the metadata provider. They have to be loaded without a referrer. */
data class TitlePictures(
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
)

/** What a page has loaded, so that the next one about the same title starts with it. */
class KnownTitle(
    /** Of the metadata provider for a title that the server doesn't have. */
    val id: String,
    val response: MediaLookupResponse,
    /** Shown until the server has its own. */
    val pictures: TitlePictures? = null,
    /** Of the user. */
    val request: MediaRequest? = null,
) {
    val mediaId: MetadataId get() = MetadataId(id)
}

private val FIRST_PICTURE_DELAY = 2.seconds
private val LAST_PICTURE_DELAY = 5.minutes

/** When to ask again for a picture that is missing. The server loads those of a new title a moment later. */
fun pictureDelay(failures: Int): Duration = (FIRST_PICTURE_DELAY * (1 shl (failures - 1).coerceIn(0, 10))).coerceAtMost(LAST_PICTURE_DELAY)
