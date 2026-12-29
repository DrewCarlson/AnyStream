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
package anystream.db

import anystream.db.converter.PresentFileListConverter
import anystream.models.MediaLinkId
import anystream.models.PresentFileVersion
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe

class PresentFileListConverterTest :
    FunSpec({
        val converter = PresentFileListConverter()

        test("everything is stored") {
            val files = listOf(PresentFileVersion(MediaLinkId("a"), "/movies/a.mkv", 5, 7, isAgreed = true, wasKept = true))
            converter.from(converter.to(files)) shouldBe files
            converter.to(null).shouldBeNull()
        }

        test("older servers have only stored ids, which nobody has agreed to") {
            converter.from("""["a","b"]""") shouldBe listOf(PresentFileVersion(MediaLinkId("a")), PresentFileVersion(MediaLinkId("b")))
            converter.from("[]").shouldNotBeNull().shouldBeEmpty()
        }
    })
