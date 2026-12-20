/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
package anystream.ui.server

import anystream.models.ContentAccess
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class ServerScreenTest :
    FunSpec({
        test("an invited user only misses what was turned off") {
            val movies = Library(LibraryId("movies"), MediaKind.MOVIE, "Movies")
            val shows = Library(LibraryId("shows"), MediaKind.TV, "Shows")
            val libraries = listOf(movies, shows)
            contentAccess(libraries, hidden = emptySet(), maxAge = null, allowsUnrated = true) shouldBe ContentAccess.All
            contentAccess(libraries, hidden = setOf(shows.id), maxAge = 12, allowsUnrated = true) shouldBe
                ContentAccess(setOf(movies.id), maxAge = 12, allowsUnrated = true)
        }
    })
