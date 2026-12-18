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
package anystream.presentation.settings

import anystream.models.api.HomeRow
import anystream.presentation.core.ScreenModel

/** Which rows the home screen has, and their order. */
sealed interface HomeSettingsScreenModel : ScreenModel {
    data object Loading : HomeSettingsScreenModel

    data class Loaded(
        /** In the order of the user, also hidden ones. */
        val rows: List<HomeRow>,
        val onRowsChange: (List<HomeRow>) -> Unit = {},
        /** Shows all rows in their usual order again, null when they already are. */
        val onReset: (() -> Unit)? = null,
        /** A change that failed and was undone. */
        val message: String? = null,
        val onMessageShown: () -> Unit = {},
    ) : HomeSettingsScreenModel

    data class LoadingFailed(
        val message: String,
        /** Null when trying again can't help. */
        val onRetry: (() -> Unit)?,
    ) : HomeSettingsScreenModel
}
