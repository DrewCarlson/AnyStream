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
package anystream.presentation.core

import anystream.presentation.library.LibrarySession

/** What a screen has loaded, so that returning to it starts from there instead of a spinner. */
class LastLoaded {
    internal var content: Any? = null

    private val parts = mutableMapOf<String, LastLoaded>()

    /** Of a library that was opened with a genre. What the user chooses there is only for this page. */
    internal var librarySession: LibrarySession? = null

    /** Of a part of the page that loads on its own. */
    fun at(part: String): LastLoaded = parts.getOrPut(part, ::LastLoaded)
}
