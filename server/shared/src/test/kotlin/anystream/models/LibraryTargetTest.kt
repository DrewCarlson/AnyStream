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
package anystream.models

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json

class LibraryTargetTest :
    FunSpec({
        val json = Json

        test("Library variant round-trips through JSON") {
            val target: LibraryTarget = LibraryTarget.Library(LibraryId("lib-1"), null)
            val encoded = json.encodeToString(LibraryTarget.serializer(), target)
            json.decodeFromString(LibraryTarget.serializer(), encoded) shouldBe target
        }

        test("Directory variant round-trips through JSON") {
            val target: LibraryTarget = LibraryTarget.Directory(DirectoryId("dir-1"))
            val encoded = json.encodeToString(LibraryTarget.serializer(), target)
            json.decodeFromString(LibraryTarget.serializer(), encoded) shouldBe target
        }

        test("MediaLink variant round-trips through JSON") {
            val target: LibraryTarget = LibraryTarget.MediaLink(MediaLinkId("ml-1"))
            val encoded = json.encodeToString(LibraryTarget.serializer(), target)
            json.decodeFromString(LibraryTarget.serializer(), encoded) shouldBe target
        }
    })
