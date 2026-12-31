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
package anystream.presentation.releases

import anystream.models.api.ReleaseFileChoice
import anystream.models.api.ReleaseFileOption
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

class ReleaseFileChoiceTest :
    FunSpec({
        fun model(vararg files: ReleaseFileOption) =
            ReleaseFileChoice(files.toList()).toModel("FOX", listOf(ReleaseLink("Nyaa", "https://site.test/1")), {}) {}

        test("files with one name are numbered, and the page of the site tells more") {
            val model = model(ReleaseFileOption("a", "Download", 4_000_000_000), ReleaseFileOption("b", "Download"))
            model.files.map { it.name to it.text } shouldContainExactly listOf("File 1" to "4.0 GB", "File 2" to null)
            model.text shouldBe "There are 2 files for FOX. The site doesn't say what is in them."
            model.links.single().siteName shouldBe "Nyaa"
        }

        test("only the names that are there twice become numbers") {
            val model = model(ReleaseFileOption("a", "Movie"), ReleaseFileOption("b", "Extras"), ReleaseFileOption("c", "Movie"))
            model.files.map { it.name to it.text } shouldContainExactly
                listOf("File 1" to "Movie", "Extras" to null, "File 3" to "Movie")
            model.text shouldBe "There are 3 files for FOX. Choose the one to download."
        }
    })
