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

import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.MediaCollection
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.TvShow
import anystream.models.UserMediaState
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable

@Poko
@Serializable
class CollectionResponse(
    val collection: MediaCollection,
    /** The requested part. */
    val items: List<CollectionItem>,
    /** Of all titles that the user can see. */
    val total: Int,
    /** Of the user who asked, for every item. */
    val userStates: Map<MetadataId, UserMediaState> = emptyMap(),
)

/** Either a movie or a show. */
@Poko
@Serializable
class CollectionItem(
    val movie: Movie? = null,
    val tvShow: TvShow? = null,
    /** To play the [movie]. */
    val mediaLinkId: MediaLinkId? = null,
)

/** To create or change a collection. */
@Serializable
data class CollectionBody(
    val name: String,
    val description: String? = null,
    /** What a new smart collection shows, it stays like that. */
    val filter: CollectionFilter? = null,
)

@Serializable
data class CollectionFilter(
    val libraryId: LibraryId,
    val query: LibraryQuery,
)

@Serializable
data class MoveCollectionItemBody(
    /** The title that then follows, null to move it to the end. */
    val before: MetadataId? = null,
)
