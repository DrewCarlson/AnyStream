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
package anystream.presentation.person

import anystream.models.MetadataId
import anystream.models.Person
import anystream.models.UserMediaState
import anystream.presentation.core.ScreenModel
import anystream.presentation.media.TitleModel

sealed interface PersonScreenModel : ScreenModel {
    data object Loading : PersonScreenModel

    /** The titles in the library, empty lists when there are none of that kind. */
    data class Loaded(
        val person: Person,
        val movies: List<PersonTitleModel>,
        val tvShows: List<PersonTitleModel>,
        val userStates: Map<MetadataId, UserMediaState>,
    ) : PersonScreenModel

    /** Also when the server is too old to have a page for people. */
    data object NotFound : PersonScreenModel

    data class LoadingFailed(
        val onRetry: () -> Unit,
    ) : PersonScreenModel
}

data class PersonTitleModel(
    val title: TitleModel,
    /** The characters and jobs, empty when unknown. */
    val role: String,
)
