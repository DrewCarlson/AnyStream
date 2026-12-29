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
package anystream.presentation.downloads

import anystream.client.json
import anystream.models.DownloadClientId
import anystream.models.DownloadClientType
import anystream.models.DownloadProtocol
import anystream.models.api.ClientDownloadInfo
import anystream.models.api.ClientDownloadState
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.ClientDownloadsResponse
import anystream.models.api.ClientStatus
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.present
import anystream.presentation.server.DownloadControl
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

private const val DOWNLOADS = "/api/client-downloads"

class ServerDownloadsPresenterTest :
    FunSpec({
        val clientId = DownloadClientId("client")

        fun download(
            id: String,
            state: ClientDownloadState,
            left: Long = 0,
            isOwn: Boolean = true,
        ) = ClientDownloadInfo(
            clientId = clientId,
            id = id,
            name = "Varnholm $id",
            protocol = DownloadProtocol.TORRENT,
            state = state,
            sizeBytes = 1_400_000_000,
            leftBytes = left,
            bytesPerSecond = 1_000_000,
            secondsLeft = 720,
            message = "No space left",
            isOwn = isOwn,
        )

        fun status(problem: ClientDownloadsProblem? = null) =
            ClientStatus(clientId, "qBittorrent", DownloadClientType.QBITTORRENT, DownloadProtocol.TORRENT, problem == null, problem)

        test("what needs attention is first, with size and time left") {
            val server = FakeServer()
            server.bodies[DOWNLOADS] = {
                json.encodeToString(
                    ClientDownloadsResponse(
                        listOf(status()),
                        listOf(
                            download("done", ClientDownloadState.SEEDING),
                            download("now", ClientDownloadState.DOWNLOADING, left = 500_000_000),
                            download("broken", ClientDownloadState.FAILED, left = 700_000_000),
                        ),
                    ),
                )
            }
            val presenter = ServerDownloadsPresenter(server.client())
            val props = ServerDownloadsProps()
            present({ presenter.model(props) }) { models ->
                val model = models.awaitModel<ServerDownloadsScreenModel> { it.downloads != null }
                val downloads = model.downloads.orEmpty()
                downloads.map { it.name } shouldBe listOf("Varnholm broken", "Varnholm now", "Varnholm done")
                downloads.map { it.problem } shouldBe listOf("No space left", null, null)
                downloads[1].detail shouldBe "0.9 of 1.4 GB · 12 min left"
                downloads[1].control shouldBe DownloadControl.PAUSE
                downloads[2].progress shouldBe null
                model.problems shouldBe emptyList()

                downloads[1].onControl()
                models.awaitModel<ServerDownloadsScreenModel> { it.feedback.message != null }.feedback.isError shouldBe true
            }
            server.requests.any { it.url.encodedPath == "$DOWNLOADS/client/now/pause" } shouldBe true
        }

        test("what was added elsewhere is apart, but can be changed all the same") {
            val server = FakeServer()
            val downloads = listOf(
                download("other", ClientDownloadState.DOWNLOADING, left = 1, isOwn = false),
                download("own", ClientDownloadState.DOWNLOADING, left = 1),
            )
            server.bodies[DOWNLOADS] = { json.encodeToString(ClientDownloadsResponse(listOf(status()), downloads)) }
            val presenter = ServerDownloadsPresenter(server.client())
            val props = ServerDownloadsProps()
            present({ presenter.model(props) }) { models ->
                val model = models.awaitModel<ServerDownloadsScreenModel> { it.downloads != null }
                model.downloads?.map { it.name } shouldBe listOf("Varnholm own")
                model.others.map { it.name } shouldBe listOf("Varnholm other")
                model.others.single().onControl()
                models.awaitModel<ServerDownloadsScreenModel> { it.feedback.message != null }
            }
            server.requests.any { it.url.encodedPath == "$DOWNLOADS/client/other/pause" } shouldBe true
        }

        test("without any program or with one that can't be reached, it says so") {
            for ((clients, problem) in listOf(
                emptyList<ClientStatus>() to "No download client is set up for this",
                listOf(status(ClientDownloadsProblem.UNREACHABLE)) to "Couldn't connect to qBittorrent",
            )) {
                val server = FakeServer()
                server.bodies[DOWNLOADS] = { json.encodeToString(ClientDownloadsResponse(clients)) }
                val presenter = ServerDownloadsPresenter(server.client())
                val props = ServerDownloadsProps()
                present({ presenter.model(props) }) { models ->
                    models.awaitModel<ServerDownloadsScreenModel> { it.downloads != null }.problems shouldBe listOf(problem)
                }
            }
        }
    })
