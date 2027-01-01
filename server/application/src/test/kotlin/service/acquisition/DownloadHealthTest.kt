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

import anystream.db.ACQUISITION_TIME
import anystream.db.createAcquisition
import anystream.models.AcquisitionKeptReason
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionState
import anystream.models.AutomationMode
import anystream.models.AutomationStateRow
import anystream.models.DirectoryId
import anystream.models.DownloadProtocol
import anystream.models.FileTransfer
import anystream.models.LibraryId
import anystream.models.MetadataId
import anystream.models.ProviderProblem
import anystream.models.ReleaseProviderId
import anystream.models.UserId
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.DownloadClientCheck
import anystream.models.api.DownloadClientWarning
import anystream.models.api.DownloadClientWarningKind
import anystream.models.api.HealthStatus
import anystream.models.api.LibraryFolderCheck
import anystream.models.api.ReleaseProviderInfo
import anystream.models.api.ReleaseProviderSettings
import anystream.models.api.ReleaseProviderStatus
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

class DownloadHealthTest :
    FunSpec({
        fun folder(
            path: String,
            transfer: FileTransfer?,
            problem: String? = null,
        ) = LibraryFolderCheck(LibraryId("library"), DirectoryId(path), path, transfer, problem)

        test("downloads that wait for somebody are only told after a day, or when a library has no names") {
            val movies = LibraryId("movies")
            val shows = LibraryId("shows")

            fun waiting(
                id: String,
                reason: AcquisitionReason,
                since: Duration,
                library: LibraryId = movies,
            ) = createAcquisition(id, MetadataId(id), library, AcquisitionState.NEEDS_ATTENTION)
                .copy(reason = reason, createdAt = ACQUISITION_TIME - 30.days, completedAt = ACQUISITION_TIME - since)

            fun check(vararg downloads: AcquisitionRow) =
                checkWaitingDownloads(downloads.toList(), mapOf(movies to "Movies", shows to "Shows"), ACQUISITION_TIME).map { it.message }

            val unclear = waiting("unclear", AcquisitionReason.FILES_UNCLEAR, since = 2.days)
            check(waiting("new", AcquisitionReason.FILES_UNCLEAR, since = 1.hours)).shouldBeEmpty()
            check(unclear) shouldBe listOf("1 download has needed attention for more than a day.")
            check(unclear, unclear, unclear.copy(state = AcquisitionState.SEEDING)).single() shouldContain "2 downloads"
            // Those that failed for good are left to a person, too.
            val failed = unclear.copy(state = AcquisitionState.FAILED)
            check(failed).shouldBeEmpty()
            check(failed.copy(gaveUpAt = ACQUISITION_TIME - 2.days)) shouldHaveSize 1
            // Also when it took days until it failed.
            check(failed.copy(gaveUpAt = ACQUISITION_TIME - 1.hours)).shouldBeEmpty()
            check(failed.copy(gaveUpAt = ACQUISITION_TIME - 1.hours, completedAt = null)).shouldBeEmpty()
            check(failed.copy(keptReason = AcquisitionKeptReason.PRIVATE_TRACKER)) shouldHaveSize 1
            // Several of the same library are one problem.
            val withoutNames = List(2) { waiting("$it", AcquisitionReason.IMPORT_NOT_SET_UP, since = 1.hours, library = shows) }
            check(*withoutNames.toTypedArray()).single() shouldContain "Shows"
        }

        test("only sites that are on and need somebody are told") {
            fun site(
                problem: ProviderProblem?,
                needsAttention: Boolean = true,
                isEnabled: Boolean = true,
                isKeyUnreadable: Boolean = false,
            ) = ReleaseProviderInfo(
                id = ReleaseProviderId("site"),
                name = "Site",
                protocol = DownloadProtocol.TORRENT,
                settings = ReleaseProviderSettings(isEnabled = isEnabled),
                isKeyUnreadable = isKeyUnreadable,
                status = ReleaseProviderStatus(problem, needsAttention = needsAttention),
            )
            val fine = listOf(
                site(problem = null, needsAttention = false),
                site(ProviderProblem.UNREACHABLE, needsAttention = false),
                site(ProviderProblem.LOGIN_REFUSED, isEnabled = false),
            )
            checkReleaseProviders(fine).shouldBeEmpty()
            val checks = checkReleaseProviders(ProviderProblem.entries.map { site(it) })
            checks.size shouldBe ProviderProblem.entries.size
            checks.all { it.status == HealthStatus.WARNING && "Site" in it.message } shouldBe true
            checkReleaseProviders(listOf(site(ProviderProblem.LOGIN_REFUSED, isKeyUnreadable = true))).single().message shouldContain
                "Enter it again"
        }

        test("what keeps the automatic downloads from working is told") {
            val on = AutomationStateRow(id = 1, mode = AutomationMode.ON)

            fun check(
                state: AutomationStateRow,
                isClockWrong: Boolean = false,
                hasProviders: Boolean = true,
                hasClients: Boolean = true,
            ) = checkAutomation(state, isClockWrong, hasProviders, hasClients).map { it.message }

            check(on).shouldBeEmpty()
            check(on.copy(pausedAt = ACQUISITION_TIME, pausedBy = UserId("user"))).shouldBeEmpty()
            check(on.copy(pausedAt = ACQUISITION_TIME, resumeAt = ACQUISITION_TIME)).shouldBeEmpty()
            check(on.copy(pausedAt = ACQUISITION_TIME)).single() shouldContain "backup was restored"
            check(on.copy(stoppedAt = ACQUISITION_TIME)).single() shouldContain "stopped"
            check(on, isClockWrong = true).single() shouldContain "time of the server"
            check(on, hasProviders = false).single() shouldContain "search site"
            check(on, hasClients = false).single() shouldContain "download client"
            // Most servers have neither, and it isn't a problem as long as nobody has turned it on.
            check(on.copy(mode = AutomationMode.SUGGEST), hasProviders = false, hasClients = false).shouldBeEmpty()
            val off = on.copy(mode = AutomationMode.OFF, stoppedAt = ACQUISITION_TIME)
            check(off, isClockWrong = true, hasProviders = false, hasClients = false).shouldBeEmpty()
        }

        test("nothing else is checked when the client can't be asked") {
            ClientDownloadsProblem.entries.forEach { problem ->
                val check = checkDownloadClients(listOf("Home" to DownloadClientCheck(isWorking = false, problem = problem))).single()
                check.status shouldBe HealthStatus.ERROR
                check.message shouldContain "Home"
            }
        }

        test("a client without problems is fine") {
            val folders = listOf(folder("/movies", FileTransfer.LINK), folder("/shows", transfer = null))
            val check = DownloadClientCheck(isWorking = true, serverFolder = "/downloads", libraryFolders = folders)
            checkDownloadClients(listOf("Home" to check))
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
            val check = DownloadClientCheck(
                isWorking = true,
                serverFolder = "/movies/downloads",
                warnings = warnings,
                libraryFolders = folders,
            )
            val (client, downloads, movies, shows) = checkDownloadClients(listOf("Home" to check))
            client.status shouldBe HealthStatus.WARNING
            client.message shouldContain "removes"
            downloads.status shouldBe HealthStatus.WARNING
            downloads.message shouldContain "/movies"
            movies.status shouldBe HealthStatus.WARNING
            movies.message shouldContain "Another disk."
            shows.status shouldBe HealthStatus.ERROR
            shows.message shouldContain "Not writable."
        }

        test("a problem with a folder is told once for all clients and libraries that have it") {
            val notWritable = "The server can't write to this folder."
            val lost = DownloadClientWarning(DownloadClientWarningKind.FOLDER_NOT_FOUND, path = "/downloads")
            val movies = folder("/data/movies", transfer = null, problem = notWritable)
            // Another library with the same folder.
            val sameFolder = LibraryFolderCheck(LibraryId("other"), DirectoryId("other"), "/data/movies", problem = notWritable)
            val torrents = DownloadClientCheck(
                isWorking = true,
                warnings = listOf(lost, DownloadClientWarning(DownloadClientWarningKind.CANNOT_LINK, path = "/data/shows")),
                libraryFolders = listOf(movies, sameFolder, folder("/data/shows", FileTransfer.COPY, "Another disk.")),
            )
            val usenet = DownloadClientCheck(
                isWorking = true,
                warnings = listOf(lost),
                libraryFolders = listOf(movies, sameFolder, folder("/data/shows", FileTransfer.MOVE)),
            )
            val clients = listOf("Torrents" to torrents, "Usenet" to usenet)
            checkDownloadClients(clients).map { it.message } shouldBe listOf(
                "Torrents is working",
                "Usenet is working",
                "The server can't find /downloads of Torrents and Usenet. Mount it at the same path, or add a path mapping.",
                "Downloads can't get into /data/movies. $notWritable",
                "Downloads are copied to /data/shows and use their space twice. Another disk.",
            )
            // What is wrong with the folder itself is told for the library.
            checkDownloadClients(clients, unusableFolders = setOf("/data/movies")).none { "/data/movies" in it.message } shouldBe true
        }
    })
