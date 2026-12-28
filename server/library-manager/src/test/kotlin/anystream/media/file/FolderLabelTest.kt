/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
package anystream.media.file

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe

class FolderLabelTest :
    FunSpec({
        val shows = listOf("Web Therapy", "Web of Harbors (2007) {tvdb-123}", "Web.Therapy.2008", "Web (2013)", "Web Therapy S01 1080p")
        for (name in shows) {
            test("the folder of a show whose name begins like a quality: $name") {
                folderLabel(name, season = null).shouldBeNull()
                folderLabel(name, season = 1).shouldBeNull()
            }
        }

        for (name in listOf("1080p", "WEB", "WEB-DL 1080p", "WEB 1080p x264-GROUP", "Web.x264-GROUP", "BluRay", "WEB (1080p)")) {
            test("a folder that only names the quality: $name") {
                folderLabel(name, season = 1) shouldBe FolderLabel(FolderKind.OTHER, isWholeName = true)
            }
        }

        for (name in listOf("WEB S01", "WEB Season 1", "WEB Extras")) {
            test("a folder that names a part besides the quality isn't a show: $name") {
                folderLabel(name, season = 1).shouldNotBeNull()
            }
        }
    })
