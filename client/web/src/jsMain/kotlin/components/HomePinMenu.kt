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
package anystream.components

import androidx.compose.runtime.Composable
import anystream.LocalAnyStreamClient
import anystream.models.Library
import anystream.models.api.PinnedRowId
import anystream.models.api.PinnedRowType
import anystream.presentation.home.HomePin
import anystream.presentation.home.rememberHomePin

/** Shows a collection, playlist or library on the home screen, or removes it from there. */
internal fun HomePin.menuItem(): ContextMenuItem =
    ContextMenuItem.action(label, icon = if (isPinned) "bi-house-fill" else "bi-house") { toggle() }

/** For what was added to the library last. Null while it is unknown, and on older servers. */
@Composable
internal fun rememberLibraryPin(library: Library): HomePin? {
    val toaster = LocalToaster.current
    return rememberHomePin(
        library = LocalAnyStreamClient.current.library,
        id = PinnedRowId(PinnedRowType.LIBRARY, library.id.value),
        onFailure = { toaster.show(it, ToastLevel.Error) },
    )
}
