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

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.models.LibraryId
import anystream.models.LibraryQuery

/** How the user browses a library, kept while other screens are open. */
@Stable
class LibrarySession {
    internal var query by mutableStateOf(LibraryQuery())

    /** Coming back needs all of them to find the place where the user left. */
    internal var itemCount = 0
}

@Stable
class LibrarySessions {
    private val sessions = mutableMapOf<LibraryId, LibrarySession>()

    operator fun get(libraryId: LibraryId): LibrarySession = sessions.getOrPut(libraryId, ::LibrarySession)
}
