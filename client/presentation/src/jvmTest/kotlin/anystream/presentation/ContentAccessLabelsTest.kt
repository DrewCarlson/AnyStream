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
package anystream.presentation

import anystream.models.ContentAccess
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.Permission
import anystream.presentation.profile.label
import anystream.presentation.profile.maxAgeOptions
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

class ContentAccessLabelsTest :
    FunSpec({
        test("what a profile can see is described") {
            val movies = Library(LibraryId("movies"), MediaKind.MOVIE, "Movies")
            val viewer = setOf(Permission.ViewCollection)
            ContentAccess(setOf(movies.id), maxAge = 0).label(viewer, listOf(movies)) shouldBe "For all ages · Movies"
            ContentAccess(emptySet()).label(viewer, listOf(movies)) shouldBe "No libraries"
            ContentAccess.All.label(viewer, listOf(movies)).shouldBeNull()
            ContentAccess(maxAge = 12).label(setOf(Permission.Global), listOf(movies)).shouldBeNull()
            ContentAccess.All.maxAgeOptions.first() shouldBe (null to "None")
            ContentAccess(maxAge = 11).maxAgeOptions shouldContain (11 to "Up to age 11")
        }
    })
