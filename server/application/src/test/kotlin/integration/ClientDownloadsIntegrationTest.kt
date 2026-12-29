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
package anystream.integration

import anystream.acquisition.download.ClientDownloadState
import anystream.acquisition.download.ClientFile
import anystream.acquisition.download.DownloadClientProblem
import anystream.acquisition.download.DownloadRequest
import anystream.db.AcquisitionDao
import anystream.models.AcquisitionState
import anystream.models.ContentAccess
import anystream.models.DownloadClientId
import anystream.models.DownloadClientType
import anystream.models.DownloadProtocol
import anystream.models.Permission
import anystream.models.api.API_KEY_HEADER
import anystream.models.api.AddClientDownloadBody
import anystream.models.api.AddClientDownloadResponse
import anystream.models.api.ClientDownloadFilesResponse
import anystream.models.api.ClientDownloadsError
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.ClientDownloadsResponse
import anystream.models.api.CreateApiKeyBody
import anystream.models.api.CreateApiKeyResponse
import anystream.models.api.MAX_DOWNLOAD_FILE_BYTES
import anystream.service.acquisition.FakeDownloadClients
import anystream.service.acquisition.FakeDownloadProgram
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.contentType
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeFully
import kotlinx.serialization.json.Json
import kotlin.io.encoding.Base64
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.writeText

private const val DOWNLOADS = "/api/client-downloads"
private const val LINK = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=Movie"
private const val NZB = "<nzb></nzb>"

private suspend fun HttpResponse.shouldFailWith(
    expected: HttpStatusCode,
    problem: ClientDownloadsProblem,
) {
    status shouldBe expected
    body<ClientDownloadsError>().problem shouldBe problem
}

/** Only says how large it is, since the tests don't have enough memory for more. */
private class LargeBody(
    override val contentLength: Long,
    private val body: AddClientDownloadBody,
) : OutgoingContent.WriteChannelContent() {
    override val contentType = ContentType.Application.Json

    override suspend fun writeTo(channel: ByteWriteChannel) = channel.writeFully(Json.encodeToString(body).encodeToByteArray())
}

/** The server sends it a moment after the answer. */
private suspend fun FakeDownloadProgram.awaitRequest(): DownloadRequest = awaitValue("the request") { requests.singleOrNull() }

class ClientDownloadsIntegrationTest :
    FunSpec({
        suspend fun IntegrationTestScope.send(
            session: String,
            method: HttpMethod,
            path: String = DOWNLOADS,
            body: AddClientDownloadBody? = null,
        ): HttpResponse =
            client.request(path) {
                this.method = method
                withSession(session)
                if (body != null) {
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }
            }

        suspend fun IntegrationTestScope.list(session: String): ClientDownloadsResponse = send(session, HttpMethod.Get).body()

        test("the downloads of both clients are listed, also when one of them doesn't work") {
            val programs = FakeDownloadClients()
            programs.qBittorrent.add("abc") {
                sizeBytes = 100
                leftBytes = 40
                bytesPerSecond = 7
                seeders = 3
            }
            programs.sabnzbd.add("nzo", ClientDownloadState.EXTRACTING) {
                bytesPerSecond = 3
                isOwn = true
            }
            integrationTest(downloadClients = programs) {
                val admin = signupAdmin()
                list(admin).clients.shouldBeEmpty()
                val torrents = createDownloadClient(admin, DownloadClientType.QBITTORRENT).id
                val usenet = createDownloadClient(admin, DownloadClientType.SABNZBD).id

                val answer = list(admin)
                answer.clients.map { Triple(it.id, it.protocol, it.isWorking) } shouldBe listOf(
                    Triple(torrents, DownloadProtocol.TORRENT, true),
                    Triple(usenet, DownloadProtocol.USENET, true),
                )
                // The torrent was added elsewhere.
                answer.clients.map { it.bytesPerSecond } shouldBe listOf(0, 3)
                val (torrent, nzb) = answer.downloads
                torrent.run {
                    clientId shouldBe torrents
                    id shouldBe "abc"
                    leftBytes shouldBe 40
                    bytesPerSecond shouldBe 7
                    seeders shouldBe 3
                    isOwn shouldBe false
                }
                nzb.run {
                    clientId shouldBe usenet
                    state shouldBe anystream.models.api.ClientDownloadState.EXTRACTING
                    isOwn shouldBe true
                }

                programs.qBittorrent.problem = DownloadClientProblem.UNREACHABLE
                val partial = list(admin)
                partial.clients.map { it.problem } shouldBe listOf(ClientDownloadsProblem.UNREACHABLE, null)
                partial.downloads.map { it.id } shouldBe listOf("nzo")
            }
        }

        test("what is added goes to the client for it, with a tag and without waiting") {
            val programs = FakeDownloadClients()
            integrationTest(downloadClients = programs) {
                val admin = signupAdmin()
                val nzb = AddClientDownloadBody(file = Base64.encode(NZB.encodeToByteArray()), fileName = "Show.nzb")
                createDownloadClient(admin, DownloadClientType.QBITTORRENT)
                val added = send(admin, HttpMethod.Post, body = AddClientDownloadBody(link = LINK)).body<AddClientDownloadResponse>()
                programs.qBittorrent.awaitRequest().run {
                    source.magnetLink shouldBe LINK
                    name shouldBe "Movie"
                    tag shouldBe "anystream-${added.acquisitionId}"
                    waitsForStart shouldBe false
                    // Nobody removes it, so the limits of the client apply.
                    isManaged shouldBe false
                }
                awaitValue("the download in the list") {
                    list(admin).downloads.find { it.id == "added-1" && it.acquisitionId == added.acquisitionId }
                }

                send(admin, HttpMethod.Post, body = nzb).shouldFailWith(
                    HttpStatusCode.ServiceUnavailable,
                    ClientDownloadsProblem.NOT_CONFIGURED,
                )
                val usenet = createDownloadClient(admin, DownloadClientType.SABNZBD).id
                send(admin, HttpMethod.Post, body = nzb).body<AddClientDownloadResponse>().clientId shouldBe usenet
                programs.sabnzbd.awaitRequest().run {
                    source.nzbFile?.decodeToString() shouldBe NZB
                    name shouldBe "Show"
                }
                programs.sabnzbd.update("added-1", ClientDownloadState.EXTRACTING) {}
                awaitValue("the end of the download") {
                    list(admin).downloads.find { it.clientId == usenet && it.acquisitionId != null && !it.canPause }
                }

                send(admin, HttpMethod.Post, body = AddClientDownloadBody(link = LINK))
                    .shouldFailWith(HttpStatusCode.Conflict, ClientDownloadsProblem.ALREADY_ADDED)
                val invalid = send(admin, HttpMethod.Post, body = AddClientDownloadBody(link = "magnet:?dn=key12345"))
                invalid.bodyAsText() shouldNotContain "key12345"
                invalid.shouldFailWith(HttpStatusCode.UnprocessableEntity, ClientDownloadsProblem.INVALID_SOURCE)
            }
        }

        test("large NZB files are accepted, and too large ones are refused with the reason") {
            val programs = FakeDownloadClients()
            integrationTest(downloadClients = programs) {
                val admin = signupAdmin()
                createDownloadClient(admin, DownloadClientType.SABNZBD)

                val body = AddClientDownloadBody(file = Base64.encode(NZB.encodeToByteArray()), fileName = "Show.nzb")

                suspend fun send(length: Long): HttpResponse =
                    client.request(DOWNLOADS) {
                        method = HttpMethod.Post
                        withSession(admin)
                        setBody(LargeBody(length, body))
                    }
                // The largest file in Base64.
                send(MAX_DOWNLOAD_FILE_BYTES / 3 * 4L).status shouldBe HttpStatusCode.OK
                programs.sabnzbd.awaitRequest()
                send(MAX_DOWNLOAD_FILE_BYTES * 2L).shouldFailWith(HttpStatusCode.PayloadTooLarge, ClientDownloadsProblem.FILE_TOO_LARGE)
            }
        }

        test("downloads that the server has added are changed by it, and never imported") {
            val programs = FakeDownloadClients()
            val program = programs.qBittorrent
            integrationTest("/media\n└── [Movies]", downloadClients = programs) {
                val admin = signupAdmin()
                val path = "$DOWNLOADS/${createDownloadClient(admin, DownloadClientType.QBITTORRENT).id}/added-1"
                val added = send(admin, HttpMethod.Post, body = AddClientDownloadBody(link = LINK)).body<AddClientDownloadResponse>()
                val id = added.acquisitionId
                program.awaitRequest()

                suspend fun awaitState(state: AcquisitionState) =
                    awaitValue("the state $state") {
                        graph.acquisitionTracker.wake()
                        AcquisitionDao(db).find(id)?.takeIf { it.state == state }
                    }
                awaitState(AcquisitionState.DOWNLOADING)
                val folder = fs.getPath("/downloads").createDirectories()
                folder.resolve("Movie.mkv").writeText("movie")
                program.files["added-1"] = listOf(ClientFile(0, "Movie.mkv", 5))
                program.update("added-1", ClientDownloadState.SEEDING) {
                    this.folder = "$folder"
                    sizeBytes = 5
                    ratio = 100.0
                }
                awaitState(AcquisitionState.SEEDING)
                fs.getPath("/media/Movies").listDirectoryEntries().shouldBeEmpty()

                send(admin, HttpMethod.Delete, "$path?withFiles=true").status shouldBe HttpStatusCode.NoContent
                awaitState(AcquisitionState.CANCELLED)
                awaitValue("the removal") { program.changes.find { it == "remove added-1 with files" } } shouldBe
                    "remove added-1 with files"
            }
        }

        test("a download is changed, but neither an unknown one nor all of them") {
            val programs = FakeDownloadClients()
            val program = programs.qBittorrent
            program.add("abc")
            program.files["abc"] = listOf(ClientFile(0, "Movie/Movie.mkv", 10))
            integrationTest(downloadClients = programs) {
                val admin = signupAdmin()
                val path = "$DOWNLOADS/${createDownloadClient(admin, DownloadClientType.QBITTORRENT).id}"
                send(admin, HttpMethod.Get, "$path/abc/files")
                    .body<ClientDownloadFilesResponse>()
                    .files
                    .single()
                    .path shouldBe
                    "Movie/Movie.mkv"

                listOf("missing", "all").forEach { id ->
                    listOf(HttpMethod.Post to "/pause", HttpMethod.Post to "/resume", HttpMethod.Delete to "", HttpMethod.Get to "/files")
                        .forEach { (method, action) ->
                            send(admin, method, "$path/$id$action").shouldFailWith(
                                HttpStatusCode.NotFound,
                                ClientDownloadsProblem.NOT_FOUND,
                            )
                        }
                }
                send(admin, HttpMethod.Delete, "$path/abc?withFiles=maybe").status shouldBe HttpStatusCode.UnprocessableEntity
                program.changes.shouldBeEmpty()

                send(admin, HttpMethod.Post, "$path/abc/pause").status shouldBe HttpStatusCode.NoContent
                send(admin, HttpMethod.Post, "$path/abc/resume").status shouldBe HttpStatusCode.NoContent
                send(admin, HttpMethod.Delete, "$path/abc").status shouldBe HttpStatusCode.NoContent
                program.add("abc")
                send(admin, HttpMethod.Delete, "$path/abc?withFiles=true").status shouldBe HttpStatusCode.NoContent
                program.changes.toList() shouldBe listOf("pause abc", "resume abc", "remove abc", "remove abc with files")

                send(admin, HttpMethod.Post, "$DOWNLOADS/${DownloadClientId("other")}/abc/pause")
                    .shouldFailWith(HttpStatusCode.ServiceUnavailable, ClientDownloadsProblem.NOT_CONFIGURED)
            }
        }

        test("files that another torrent needs are only kept knowingly") {
            val programs = FakeDownloadClients()
            val program = programs.qBittorrent
            listOf("abc", "def").forEach { id ->
                program.add(id, ClientDownloadState.SEEDING) {
                    folder = "/downloads"
                    sizeBytes = 10
                }
                program.files[id] = listOf(ClientFile(0, "Movie/Movie.mkv", 10))
            }
            integrationTest(downloadClients = programs) {
                val admin = signupAdmin()
                val path = "$DOWNLOADS/${createDownloadClient(admin, DownloadClientType.QBITTORRENT).id}/abc"
                send(admin, HttpMethod.Delete, "$path?withFiles=true")
                    .shouldFailWith(HttpStatusCode.Conflict, ClientDownloadsProblem.FILES_SHARED)
                program.changes.shouldBeEmpty()
                send(admin, HttpMethod.Delete, path).status shouldBe HttpStatusCode.NoContent
                program.changes.toList() shouldBe listOf("remove abc")
            }
        }

        test("the files of a finished Usenet download are deleted by the server, or the download stays") {
            val programs = FakeDownloadClients()
            val program = programs.sabnzbd
            listOf("known" to "/data", "unknown" to "/elsewhere").forEach { (id, parent) ->
                program.add(id, ClientDownloadState.FINISHED) {
                    folder = "$parent/Movie"
                    isFolderExclusive = true
                }
            }
            integrationTest(downloadClients = programs) {
                val admin = signupAdmin()
                val path = "$DOWNLOADS/${createDownloadClient(admin, DownloadClientType.SABNZBD).id}"
                val folder = fs.getPath("/data/Movie").createDirectories()
                folder.resolve("Movie.mkv").writeText("movie")

                send(admin, HttpMethod.Delete, "$path/unknown?withFiles=true")
                    .shouldFailWith(HttpStatusCode.UnprocessableEntity, ClientDownloadsProblem.FILES_NOT_DELETED)
                program.changes.shouldBeEmpty()
                send(admin, HttpMethod.Delete, "$path/known?withFiles=true").status shouldBe HttpStatusCode.NoContent
                folder.exists() shouldBe false
                program.downloads.keys.toSet() shouldBe setOf("unknown")
            }
        }

        test("only those who manage downloads and can see every title have access") {
            val programs = FakeDownloadClients()
            programs.qBittorrent.add("abc")
            integrationTest(downloadClients = programs) {
                val admin = signupAdmin()
                val path = "$DOWNLOADS/${createDownloadClient(admin, DownloadClientType.QBITTORRENT).id}/abc"
                val viewer = signupInvited(admin, "viewer", ContentAccess.All)
                val downloader = signup("downloader", createInvite(admin, ContentAccess.All, Permission.ManageTorrents))
                val limited = signup("limited", createInvite(admin, ContentAccess(maxAge = 12), Permission.ManageTorrents))

                list(downloader).downloads.map { it.id } shouldBe listOf("abc")
                listOf(viewer, limited).forEach { session ->
                    send(session, HttpMethod.Get).run {
                        status shouldBe HttpStatusCode.Forbidden
                        bodyAsText() shouldNotContain "abc"
                    }
                    send(session, HttpMethod.Get, "$path/files").status shouldBe HttpStatusCode.Forbidden
                    send(session, HttpMethod.Post, "$path/pause").status shouldBe HttpStatusCode.Forbidden
                    send(session, HttpMethod.Delete, path).status shouldBe HttpStatusCode.Forbidden
                    send(session, HttpMethod.Post, body = AddClientDownloadBody(link = LINK)).status shouldBe HttpStatusCode.Forbidden
                }
                programs.qBittorrent.changes.shouldBeEmpty()
                programs.qBittorrent.requests.shouldBeEmpty()
            }
        }

        test("a read-only key can list downloads, but not change them") {
            val programs = FakeDownloadClients()
            programs.qBittorrent.add("abc")
            integrationTest(downloadClients = programs) {
                val admin = signupAdmin()
                val path = "$DOWNLOADS/${createDownloadClient(admin, DownloadClientType.QBITTORRENT).id}/abc"
                val key = client
                    .request("/api/api-keys") {
                        method = HttpMethod.Post
                        withSession(admin)
                        contentType(ContentType.Application.Json)
                        setBody(CreateApiKeyBody("Dashboard", isReadOnly = true))
                    }.body<CreateApiKeyResponse>()
                    .key
                client
                    .get(DOWNLOADS) { header(API_KEY_HEADER, key) }
                    .body<ClientDownloadsResponse>()
                    .downloads.size shouldBe 1
                val change = client.request("$path/pause") {
                    method = HttpMethod.Post
                    header(API_KEY_HEADER, key)
                }
                change.status shouldBe HttpStatusCode.Forbidden
                programs.qBittorrent.changes.shouldBeEmpty()
            }
        }
    })
