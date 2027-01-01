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
package anystream.service.rename

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import kotlin.io.path.createDirectory
import kotlin.io.path.readText
import kotlin.io.path.writeText

class RenameDiskTest :
    FunSpec({
        test("native moves preserve identity and refuse occupied names").config(enabled = RenameDisk.supported) {
            val root = Files.createTempDirectory("rename-test").toRealPath()
            try {
                val folder = root.resolve("old").createDirectory()
                val file = folder.resolve("old.mkv")
                val other = folder.resolve("other.mkv")
                file.writeText("first")
                other.writeText("second")
                val key = file.identity()
                shouldThrow<FileAlreadyExistsException> { RenameDisk.rename(root, file, other, key) }
                other.readText() shouldBe "second"
                RenameDisk.rename(root, file, folder.resolve("new.mkv"), key)
                RenameDisk.rename(root, folder, root.resolve("new"), folder.identity())
                root.resolve("new/new.mkv").identity() shouldBe key
                root.resolve("new/new.mkv").readText() shouldBe "first"
            } finally {
                root.toFile().deleteRecursively()
            }
        }

        test("a name cannot contain a path or a hidden temporary file") {
            listOf("", ".", "..", "/outside", "../test", ".temp", "NUL", "bad.", "a\\b", "x".repeat(256)).filter(::safeName) shouldBe
                emptyList()
            safeName("Alien (1979) [4K].mkv") shouldBe true
        }
    })
