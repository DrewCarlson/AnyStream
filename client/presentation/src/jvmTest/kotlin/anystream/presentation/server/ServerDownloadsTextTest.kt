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
package anystream.presentation.server

import anystream.client.api.ServerDownloadsException
import anystream.models.AcquisitionId
import anystream.models.DirectoryId
import anystream.models.DownloadClientId
import anystream.models.DownloadClientType
import anystream.models.DownloadProtocol
import anystream.models.FileTransfer
import anystream.models.LibraryId
import anystream.models.api.ClientDownloadInfo
import anystream.models.api.ClientDownloadState
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.DownloadClientCheck
import anystream.models.api.DownloadClientWarning
import anystream.models.api.DownloadClientWarningKind
import anystream.models.api.LibraryFolderCheck
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

class ServerDownloadsTextTest :
    FunSpec({
        fun download(
            state: ClientDownloadState?,
            protocol: DownloadProtocol = DownloadProtocol.TORRENT,
            leftBytes: Long = 0,
            bytesPerSecond: Long = 0,
            uploadBytesPerSecond: Long = 0,
            secondsLeft: Long? = null,
            ratio: Double? = null,
            acquisitionId: AcquisitionId? = null,
            canPause: Boolean = true,
        ) = ClientDownloadInfo(
            clientId = DownloadClientId("client"),
            id = "id",
            name = "Varnholm",
            protocol = protocol,
            state = state,
            sizeBytes = 1000,
            leftBytes = leftBytes,
            bytesPerSecond = bytesPerSecond,
            uploadBytesPerSecond = uploadBytesPerSecond,
            secondsLeft = secondsLeft,
            ratio = ratio,
            acquisitionId = acquisitionId,
            canPause = canPause,
        )

        fun ClientDownloadInfo.shown(clientName: String? = null) = details(clientName) { "$it B" }

        test("a running download tells its progress, speed and time") {
            download(ClientDownloadState.DOWNLOADING, leftBytes = 250, bytesPerSecond = 5, secondsLeft = 3 * 3600 + 120)
                .shown("Home")
                .shouldContainExactly("Downloading", "75%", "1000 B", "5 B/s", "3 h 2 min left", "Home")
        }

        test("only a seeding download tells its ratio and upload") {
            download(ClientDownloadState.SEEDING, uploadBytesPerSecond = 7, ratio = 1.05)
                .shown()
                .shouldContainExactly("Seeding", "1000 B", "Ratio 1.05", "Uploading at 7 B/s")
            download(ClientDownloadState.DOWNLOADING, leftBytes = 1000, uploadBytesPerSecond = 7, ratio = 0.5)
                .shown()
                .shouldContainExactly("Downloading", "1000 B")
        }

        test("a finished download has no progress, even with files that were left out") {
            download(ClientDownloadState.FINISHED, leftBytes = 250).percentDone.shouldBeNull()
            download(ClientDownloadState.PAUSED, leftBytes = 250).percentDone shouldBe 75.0
        }

        test("what needs attention is separate from what a newer server sends") {
            download(ClientDownloadState.FAILED).group shouldBe ServerDownloadGroup.PROBLEM
            download(ClientDownloadState.FILES_MISSING).group shouldBe ServerDownloadGroup.PROBLEM
            download(null).group shouldBe ServerDownloadGroup.WAITING
            download(null).stateLabel shouldBe "Unknown status"
        }

        test("downloads can be paused until all data is there") {
            download(ClientDownloadState.DOWNLOADING).control shouldBe DownloadControl.PAUSE
            download(ClientDownloadState.PAUSED).control shouldBe DownloadControl.RESUME
            download(ClientDownloadState.DOWNLOADING, canPause = false).control.shouldBeNull()
            listOf(ClientDownloadState.EXTRACTING, ClientDownloadState.SEEDING, ClientDownloadState.FAILED, null).forEach {
                download(it).control.shouldBeNull()
            }
        }

        test("the server starts its own downloads by itself") {
            download(ClientDownloadState.WAITING_FOR_START).control shouldBe DownloadControl.RESUME
            download(ClientDownloadState.WAITING_FOR_START, acquisitionId = AcquisitionId("own")).control.shouldBeNull()
        }

        test("a time that nobody knows isn't shown") {
            formatTimeLeft(0).shouldBeNull()
            formatTimeLeft(8_640_000).shouldBeNull()
            formatTimeLeft(59) shouldBe "59 s left"
            formatTimeLeft(90_000) shouldBe "1 d 1 h left"
        }

        test("problems name the client at the start and within a sentence") {
            ClientDownloadsProblem.LOGIN_REFUSED.title() shouldBe "The download client rejected the login"
            ClientDownloadsProblem.UNREACHABLE.title() shouldBe "Couldn't connect to the download client"
            ClientDownloadsProblem.LOGIN_REFUSED.title("qBittorrent") shouldBe "qBittorrent rejected the login"
        }

        test("the login of each client is found in another place") {
            ClientDownloadsProblem.LOGIN_REFUSED
                .advice(
                    DownloadClientType.SABNZBD,
                    AdviceReader.ADMINISTRATOR,
                ).shouldNotBeNull() shouldContain
                "API key"
            ClientDownloadsProblem.LOGIN_REFUSED
                .advice(
                    DownloadClientType.QBITTORRENT,
                    AdviceReader.ADMINISTRATOR,
                ).shouldNotBeNull() shouldContain
                "blocks the server"
        }

        test("nobody is sent to where they are already, or to where they can't go") {
            DownloadClientType.entries.forEach { type ->
                ClientDownloadsProblem.LOGIN_REFUSED.advice(type, AdviceReader.SETTINGS).shouldNotBeNull() shouldNotContain "settings"
                ClientDownloadsProblem.entries.filter { it.needsChange }.forEach {
                    it.advice(type, AdviceReader.USER).shouldNotBeNull() shouldContain "Ask a server administrator"
                }
            }
        }

        test("only a problem of the client is explained with it") {
            ServerDownloadsException(ClientDownloadsProblem.ALREADY_ADDED).downloadsExplanation() shouldBe
                "This download has already been added."
            IllegalStateException("secret detail").downloadsExplanation() shouldBe "Check your connection and try again."
        }

        test("a folder with two names is shown with both") {
            fun check(serverFolder: String?) =
                DownloadClientCheck(isWorking = true, version = "5.1", folder = "/downloads", serverFolder = serverFolder, freeBytes = 9)
                    .summary("qBittorrent") { "$it B" }
            check("/mnt/data") shouldBe "Connected to qBittorrent 5.1 · Saves to /downloads, which is /mnt/data on this server · 9 B free"
            check("/downloads") shouldBe "Connected to qBittorrent 5.1 · Saves to /downloads · 9 B free"
        }

        test("only folders that can't be used are a problem") {
            fun folder(
                path: String,
                transfer: FileTransfer?,
                problem: String?,
            ) = LibraryFolderCheck(LibraryId("library"), DirectoryId(path), path, transfer, problem)
            val check = DownloadClientCheck(
                isWorking = true,
                libraryFolders = listOf(
                    folder("/movies", FileTransfer.COPY, "Another disk."),
                    folder("/shows", transfer = null, problem = "It's missing."),
                    folder("/music", transfer = null, problem = null),
                ),
            )
            check.folderProblems shouldContainExactly listOf("/shows: It's missing.")
            check.libraryFolders.map { it.transferText } shouldContainExactly
                listOf("Files are copied", "It's missing.", "Not known until the first download")
        }

        test("warnings name the folder and category they are about") {
            DownloadClientWarning(DownloadClientWarningKind.FOLDER_NOT_FOUND, path = "/downloads")
                .text("SABnzbd", "anystream")
                .shouldNotBeNull() shouldContain "/downloads"
            DownloadClientWarning(DownloadClientWarningKind.CANNOT_LINK, path = "/media/movies")
                .text("qBittorrent", "anystream")
                .shouldNotBeNull() shouldContain "copied to /media/movies"
            DownloadClientWarning(DownloadClientWarningKind.CATEGORY_MISSING)
                .text("SABnzbd", "films")
                .shouldNotBeNull() shouldContain "\"films\""
            DownloadClientWarning(null, message = "Something new").text("SABnzbd", "films") shouldBe "Something new"
            DownloadClientWarning(null).text("SABnzbd", "films").shouldBeNull()
        }
    })
