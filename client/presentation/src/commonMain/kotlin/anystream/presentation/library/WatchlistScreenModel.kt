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
package anystream.presentation.library

import anystream.presentation.core.ScreenModel
import anystream.presentation.media.MediaCardAction
import anystream.presentation.media.MediaCardModel

sealed interface WatchlistScreenModel : ScreenModel {
    data object Loading : WatchlistScreenModel

    data class Loaded(
        /** What was added last comes first. */
        val cards: List<MediaCardModel>,
        /** Then an older server doesn't tell what is on it. */
        val isHiddenOnHome: Boolean = false,
        val onChange: (MediaCardAction.Change) -> Unit = {},
        val isRefreshing: Boolean = false,
        val onRefresh: () -> Unit = {},
        /** Something that failed. */
        val message: String? = null,
        val onMessageShown: () -> Unit = {},
    ) : WatchlistScreenModel

    data class LoadingFailed(
        val onRetry: () -> Unit,
    ) : WatchlistScreenModel
}
