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

import anystream.models.CreditJob
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.Person
import anystream.models.TvShow
import anystream.models.UserMediaState
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable

/** A person with their titles in the library, newest first. */
@Poko
@Serializable
class PersonResponse(
    val person: Person,
    val movies: List<Movie> = emptyList(),
    val tvShows: List<TvShow> = emptyList(),
    /** The characters played in each title. */
    val characters: Map<MetadataId, List<String>> = emptyMap(),
    val jobs: Map<MetadataId, List<CreditJob>> = emptyMap(),
    val userStates: Map<MetadataId, UserMediaState> = emptyMap(),
)
