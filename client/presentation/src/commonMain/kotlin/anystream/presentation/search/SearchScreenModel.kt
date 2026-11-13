/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.presentation.search

import anystream.models.api.SearchResponse
import anystream.presentation.core.ScreenModel

data class SearchScreenModel(
    val query: String = "",
    val state: State = State.Idle,
    /** True while [state] is not up to date with [query], such as when results are being refined. */
    val isSearching: Boolean = false,
    val onQueryChanged: (String) -> Unit = {},
) : ScreenModel {
    sealed interface State {
        /** Nothing to search for. */
        data object Idle : State

        data object Loading : State

        data class Loaded(
            val results: SearchResponse,
        ) : State

        data class NoResults(
            val query: String,
        ) : State

        data class LoadingFailed(
            val onRetry: () -> Unit,
        ) : State
    }
}
