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

import anystream.models.DirectoryId
import anystream.models.FileTransfer
import anystream.models.LibraryId
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.DownloadClientCheck
import anystream.models.api.DownloadClientWarning
import anystream.models.api.DownloadClientWarningKind
import anystream.models.api.HealthStatus
import anystream.models.api.LibraryFolderCheck
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

class DownloadHealthTest :
    FunSpec({
        fun folder(
            path: String,
            transfer: FileTransfer?,
            problem: String? = null,
        ) = LibraryFolderCheck(LibraryId("library"), DirectoryId(path), path, transfer, problem)

        test("nothing else is checked when the client can't be asked") {
            ClientDownloadsProblem.entries.forEach { problem ->
                val check = DownloadClientCheck(isWorking = false, problem = problem).toHealthChecks("Home").single()
                check.status shouldBe HealthStatus.ERROR
                check.message shouldContain "Home"
            }
        }

        test("a client without problems is fine") {
            val folders = listOf(folder("/movies", FileTransfer.LINK), folder("/shows", transfer = null))
            DownloadClientCheck(isWorking = true, serverFolder = "/downloads", libraryFolders = folders)
                .toHealthChecks("Home")
                .map { it.status to it.message } shouldBe
                listOf(
                    HealthStatus.OK to "Home is working",
                    HealthStatus.OK to "/downloads",
                    HealthStatus.OK to "/movies",
                    HealthStatus.OK to "/shows",
                )
        }

        test("every problem is told where it belongs") {
            val warnings = listOf(
                DownloadClientWarning(DownloadClientWarningKind.REMOVES_DOWNLOADS),
                DownloadClientWarning(DownloadClientWarningKind.FOLDER_IN_LIBRARY, path = "/movies"),
                DownloadClientWarning(DownloadClientWarningKind.CANNOT_LINK, path = "/movies"),
            )
            val folders = listOf(
                folder("/movies", FileTransfer.COPY, "Another disk."),
                folder("/shows", transfer = null, problem = "Not writable."),
            )
            val (client, downloads, movies, shows) = DownloadClientCheck(
                isWorking = true,
                serverFolder = "/movies/downloads",
                warnings = warnings,
                libraryFolders = folders,
            ).toHealthChecks("Home")
            client.status shouldBe HealthStatus.WARNING
            client.message shouldContain "removes"
            downloads.status shouldBe HealthStatus.WARNING
            downloads.message shouldContain "/movies"
            movies.status shouldBe HealthStatus.WARNING
            movies.message shouldContain "Another disk."
            shows.status shouldBe HealthStatus.ERROR
            shows.message shouldContain "Not writable."
        }
    })
