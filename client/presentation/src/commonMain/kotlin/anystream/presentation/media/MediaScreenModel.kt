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

import anystream.client.util.CommandFeedback
import anystream.models.api.MediaLookupResponse
import anystream.presentation.core.ScreenModel
import anystream.presentation.model.MenuOptionModel

sealed interface MediaScreenModel : ScreenModel {
    data object Loading : MediaScreenModel

    data class Loaded(
        val response: MediaLookupResponse,
        val menuOptions: List<MenuOptionModel>,
        val feedback: CommandFeedback? = null,
        val onFeedbackShown: () -> Unit = {},
    ) : MediaScreenModel

    data class LoadingFailed(
        val onRetry: () -> Unit,
    ) : MediaScreenModel
}
