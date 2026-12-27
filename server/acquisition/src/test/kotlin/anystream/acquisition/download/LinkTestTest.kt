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
package anystream.acquisition.download

import anystream.models.FileTransfer
import com.google.common.jimfs.Configuration
import com.google.common.jimfs.Jimfs
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.nio.file.FileSystemException
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.setOwner
import kotlin.io.path.writeText

class LinkTestTest :
    FunSpec({
        val fileSystem = Jimfs.newFileSystem(
            Configuration
                .unix()
                .toBuilder()
                .setAttributeViews("basic", "owner")
                .build(),
        )
        val downloads = fileSystem.getPath("/downloads").createDirectories()
        val movies = fileSystem.getPath("/media/movies").createDirectories()
        val shows = fileSystem.getPath("/media/shows").createDirectories()
        afterSpec { fileSystem.close() }
        afterTest {
            listOf(downloads, movies, shows).forEach { it.listDirectoryEntries(".*").shouldBeEmpty() }
        }

        /** Like a second disk for the shows. */
        val otherDisk = LinkTest { link, file ->
            if (link.startsWith(shows)) throw FileSystemException("$link", "$file", "Invalid cross-device link")
            java.nio.file.Files
                .createLink(link, file)
        }

        test("each folder is tested with a real link") {
            LinkTest()
                .testFolders(downloads, listOf(movies, shows), keepsFiles = true)
                .map { it.transfer } shouldContainExactly listOf(FileTransfer.LINK, FileTransfer.LINK)
        }

        test("files are copied to another disk") {
            val (first, second) = otherDisk.testFolders(downloads, listOf(movies, shows), keepsFiles = true)
            first.transfer shouldBe FileTransfer.LINK
            second.transfer shouldBe FileTransfer.COPY
            second.problem!! shouldContain "another disk"
        }

        test("files that the client doesn't need are moved") {
            otherDisk.testFolders(downloads, listOf(shows), keepsFiles = false).single().transfer shouldBe FileTransfer.MOVE
        }

        test("a folder that can't be written says nothing before the first download") {
            val result = LinkTest().testFolders(fileSystem.getPath("/missing"), listOf(movies), keepsFiles = true).single()
            result.transfer.shouldBeNull()
            result.problem.shouldBeNull()

            val file = downloads.resolve("Movie.mkv").apply { writeText("movie") }
            LinkTest().testFile(file, movies, keepsFiles = true).transfer shouldBe FileTransfer.LINK
            file.exists() shouldBe true
        }

        test("disks without hard links aren't taken for files of another user") {
            val test = LinkTest { link, file -> throw FileSystemException("$link", "$file", "Operation not permitted") }
            // The server has just created this file itself.
            val result = test.testFolders(downloads, listOf(movies), keepsFiles = true).single()
            result.transfer shouldBe FileTransfer.COPY
            result.problem!! shouldContain "doesn't support hard links"

            val file = downloads.resolve("Movie.mkv").apply { writeText("movie") }
            test.testFile(file, movies, keepsFiles = true).problem!! shouldContain "doesn't support hard links"
            file.setOwner(fileSystem.userPrincipalLookupService.lookupPrincipalByName("somebody"))
            test.testFile(file, movies, keepsFiles = true).problem!! shouldContain "another user"
        }

        test("a missing library folder") {
            val result = LinkTest().testFolders(downloads, listOf(fileSystem.getPath("/gone")), keepsFiles = true).single()
            result.transfer.shouldBeNull()
            result.problem!! shouldContain "missing"
        }
    })
