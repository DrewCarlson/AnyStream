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
package anystream.util

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class TemporaryFilesTest :
    FunSpec({
        listOf(
            RECYCLE_BIN,
            createTemporaryName(),
            ".Anystream-Bin",
            ".anystream-1.mkv",
            "Movie.mkv.tmp",
            "Movie.TMP",
        ).forEach { name ->
            test("$name is never a part of a library") { isHiddenFromLibrary(name) shouldBe true }
        }

        listOf("Movie.mkv", ".hidden", "anystream-bin", "tmp", "Movie.tmp.mkv", "The.anystream-bin", "").forEach { name ->
            test("'$name' can be in a library") { isHiddenFromLibrary(name) shouldBe false }
        }
    })
