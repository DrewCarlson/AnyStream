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
package anystream.service.acquisition

import anystream.models.MediaLinkId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe

class SentFilesTest :
    FunSpec({
        val file = MediaLinkId("file")

        test("a file is in use until its last download has ended") {
            val files = SentFiles()
            files.during(file) {
                files.during(file) { files.findAll() shouldBe setOf(file) }
                files.findAll() shouldBe setOf(file)
                files.during(MediaLinkId("other")) { files.findAll().size shouldBe 2 }
            }
            files.findAll().shouldBeEmpty()
        }

        test("a download that breaks off doesn't block the file") {
            val files = SentFiles()
            shouldThrow<IllegalStateException> { files.during(file) { error("Disconnected") } }
            files.findAll().shouldBeEmpty()
        }
    })
