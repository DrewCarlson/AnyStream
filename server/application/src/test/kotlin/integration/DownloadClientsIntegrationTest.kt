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

import anystream.acquisition.download.DownloadClientProblem
import anystream.acquisition.download.DownloadClientStatus
import anystream.config.AnyStreamConfig
import anystream.db.CONFIGURATION_TAKEN_OVER_SETTING
import anystream.db.DownloadClientDao
import anystream.db.LibraryDao
import anystream.db.USENET_LIMITS_SETTING
import anystream.models.ContentAccess
import anystream.models.DownloadClientId
import anystream.models.DownloadClientRow
import anystream.models.DownloadClientType
import anystream.models.DownloadProtocol
import anystream.models.FileTransfer
import anystream.models.Permission
import anystream.models.api.API_KEY_HEADER
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.ClientDownloadsResponse
import anystream.models.api.CreateApiKeyBody
import anystream.models.api.CreateApiKeyResponse
import anystream.models.api.DownloadClientBody
import anystream.models.api.DownloadClientCheck
import anystream.models.api.DownloadClientInfo
import anystream.models.api.DownloadClientSettings
import anystream.models.api.DownloadClientWarningKind
import anystream.models.api.DownloadClientsResponse
import anystream.models.api.HealthCheck
import anystream.models.api.HealthStatus
import anystream.models.api.PathMapping
import anystream.service.acquisition.FakeDownloadClients
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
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
import io.ktor.http.contentType
import kotlin.io.path.createDirectories
import kotlin.io.path.listDirectoryEntries
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

private const val CLIENTS = "/api/download-clients"
private const val PASSWORD = "right password"

private fun settingsOf(
    type: DownloadClientType = DownloadClientType.QBITTORRENT,
    name: String = type.name,
    url: String = "http://client.test:8080",
    username: String? = "admin",
    category: String = "anystream",
    isEnabled: Boolean = true,
    folder: String? = null,
    pathMappings: List<PathMapping> = emptyList(),
) = DownloadClientSettings(
    type = type,
    name = name,
    isEnabled = isEnabled,
    url = url,
    username = username,
    category = category,
    folder = folder,
    pathMappings = pathMappings,
    metadataLimitSeconds = 30 * 60,
    startLimitSeconds = 6 * 60 * 60,
    stalledLimitSeconds = 24 * 60 * 60,
)

private suspend fun IntegrationTestScope.send(
    session: String,
    method: HttpMethod,
    path: String = "",
    body: DownloadClientBody? = null,
): HttpResponse =
    client.request("$CLIENTS$path") {
        this.method = method
        withSession(session)
        if (body != null) {
            contentType(ContentType.Application.Json)
            setBody(body)
        }
    }

/** With the login that [FakeDownloadClients] accept. */
internal suspend fun IntegrationTestScope.createDownloadClient(
    session: String,
    type: DownloadClientType,
): DownloadClientInfo {
    val secret = if (type == DownloadClientType.SABNZBD) "right key" else PASSWORD
    return send(session, HttpMethod.Post, body = DownloadClientBody(settingsOf(type), secret)).body()
}

class DownloadClientsIntegrationTest :
    FunSpec({
        suspend fun IntegrationTestScope.findAll(session: String): List<DownloadClientInfo> =
            send(session, HttpMethod.Get).body<DownloadClientsResponse>().clients

        suspend fun IntegrationTestScope.check(
            session: String,
            body: DownloadClientBody,
        ): DownloadClientCheck = send(session, HttpMethod.Post, "/check", body).body()

        suspend fun IntegrationTestScope.findDownloads(session: String): ClientDownloadsResponse =
            client.get("/api/client-downloads") { withSession(session) }.body()

        test("clients are added, changed and deleted, and their passwords are never shown") {
            val programs = FakeDownloadClients()
            integrationTest(downloadClients = programs) {
                val admin = signupAdmin()
                val body = DownloadClientBody(settingsOf(url = " http://client.test:8080/ ", name = " Home "), PASSWORD)
                val created = send(admin, HttpMethod.Post, body = body)
                created.bodyAsText() shouldNotContain PASSWORD
                val info = created.body<DownloadClientInfo>()
                info.hasSecret shouldBe true
                info.needsSecret shouldBe false
                info.settings.url shouldBe "http://client.test:8080"
                info.settings.name shouldBe "Home"

                send(admin, HttpMethod.Get).bodyAsText() shouldNotContain PASSWORD
                val stored = DownloadClientDao(db).find(info.id).shouldNotBeNull().secret
                stored.shouldNotBeNull() shouldNotContain PASSWORD

                // Without a password, the present one is kept.
                val changed = settingsOf(url = "http://client.test:8080", name = "Attic", pathMappings = listOf(PathMapping("/a", "/b")))
                val updated = send(admin, HttpMethod.Put, "/${info.id}", DownloadClientBody(changed)).body<DownloadClientInfo>()
                updated.id shouldBe info.id
                updated.settings shouldBe changed
                updated.hasSecret shouldBe true
                findDownloads(admin).clients.single().isWorking shouldBe true
                programs.qBittorrent.configs
                    .last()
                    .secret shouldBe PASSWORD

                val removed = send(admin, HttpMethod.Put, "/${info.id}", DownloadClientBody(changed, secret = ""))
                removed.body<DownloadClientInfo>().hasSecret shouldBe false
                DownloadClientDao(db).find(info.id)?.secret.shouldBeNull()

                send(admin, HttpMethod.Put, "/unknown", DownloadClientBody(changed)).status shouldBe HttpStatusCode.NotFound
                send(admin, HttpMethod.Delete, "/${info.id}").status shouldBe HttpStatusCode.NoContent
                send(admin, HttpMethod.Delete, "/${info.id}").status shouldBe HttpStatusCode.NotFound
                findAll(admin).shouldBeEmpty()
            }
        }

        test("whether torrents are seeded is stored, and they are unless somebody says otherwise") {
            integrationTest(downloadClients = FakeDownloadClients()) {
                val admin = signupAdmin()
                val info = createDownloadClient(admin, DownloadClientType.QBITTORRENT)
                info.settings.run { seeds to seedsPrivate } shouldBe (true to true)
                val changed = DownloadClientSettings(
                    type = DownloadClientType.QBITTORRENT,
                    name = info.settings.name,
                    url = info.settings.url,
                    ratioGoal = 2.0,
                    seeds = false,
                    seedsPrivate = false,
                    metadataLimitSeconds = 30 * 60,
                    startLimitSeconds = 6 * 60 * 60,
                    stalledLimitSeconds = 24 * 60 * 60,
                )
                send(admin, HttpMethod.Put, "/${info.id}", DownloadClientBody(changed))
                findAll(admin).single().settings shouldBe changed
                DownloadClientDao(db).find(info.id).shouldNotBeNull().run { seeds to seedsPrivate } shouldBe (false to false)
            }
        }

        test("a password is only used for the server that it was entered for") {
            val programs = FakeDownloadClients()
            integrationTest(downloadClients = programs) {
                val admin = signupAdmin()
                val id = send(admin, HttpMethod.Post, body = DownloadClientBody(settingsOf(), PASSWORD)).body<DownloadClientInfo>().id
                listOf(
                    settingsOf(url = "http://other.test"),
                    settingsOf(url = "http://client.test:81"),
                    settingsOf(url = "https://client.test:8080"),
                    settingsOf(DownloadClientType.SABNZBD),
                ).forEach { settings ->
                    withClue(settings) {
                        val body = DownloadClientBody(settings, id = id)
                        listOf(HttpMethod.Post to "/check", HttpMethod.Put to "/$id").forEach { (method, path) ->
                            val answer = send(admin, method, path, body)
                            answer.status shouldBe HttpStatusCode.UnprocessableEntity
                            answer.bodyAsText() shouldContain "again"
                        }
                    }
                }
                // The check of the folders in the background can ask the first one at any time.
                programs.qBittorrent.configs
                    .map { it.url to it.secret }
                    .toSet() shouldBe setOf("http://client.test:8080" to PASSWORD)
                programs.sabnzbd.configs.shouldBeEmpty()

                val moved = settingsOf(url = "http://Client.test:8080/qbittorrent")
                check(admin, DownloadClientBody(moved, id = id)).isWorking shouldBe true
                check(admin, DownloadClientBody(settingsOf(url = "http://other.test"), PASSWORD, id)).isWorking shouldBe true
            }
        }

        test("the folder of SABnzbd isn't stored, as only SABnzbd can change it") {
            integrationTest(downloadClients = FakeDownloadClients()) {
                val admin = signupAdmin()
                val settings =
                    DownloadClientSettings(DownloadClientType.SABNZBD, "Usenet", url = "http://client.test", folder = "/downloads/torrents")
                val body = DownloadClientBody(settings, "right key")
                send(admin, HttpMethod.Post, body = body)
                    .body<DownloadClientInfo>()
                    .settings.folder
                    .shouldBeNull()
            }
        }

        test("one client is on for each protocol, and SABnzbd has no user name") {
            integrationTest(downloadClients = FakeDownloadClients()) {
                val admin = signupAdmin()
                val first = createDownloadClient(admin, DownloadClientType.QBITTORRENT)
                val usenet = createDownloadClient(admin, DownloadClientType.SABNZBD)
                val second = createDownloadClient(admin, DownloadClientType.QBITTORRENT)
                usenet.settings.username.shouldBeNull()
                findAll(admin).filter { it.settings.isEnabled }.map { it.id }.toSet() shouldBe setOf(usenet.id, second.id)
                findDownloads(admin).clients.map { it.id }.toSet() shouldBe setOf(usenet.id, second.id)
                first.id shouldNotBe second.id
            }
        }

        test("settings that can't work aren't saved") {
            integrationTest(downloadClients = FakeDownloadClients()) {
                val admin = signupAdmin()
                listOf(
                    settingsOf(name = " "),
                    settingsOf(name = "x".repeat(65)),
                    settingsOf(url = "client.test:8080"),
                    settingsOf(url = "http://user:pass@client.test"),
                    settingsOf(category = ""),
                    settingsOf(category = "a/b"),
                    settingsOf(pathMappings = listOf(PathMapping("/a", ""))),
                    settingsOf(pathMappings = listOf(PathMapping("downloads", "/a"))),
                    DownloadClientSettings(type = null, name = "Name", url = "http://client.test"),
                    DownloadClientSettings(DownloadClientType.QBITTORRENT, "Name", url = "http://client.test", ratioGoal = -1.0),
                    DownloadClientSettings(DownloadClientType.QBITTORRENT, "Name", url = "http://client.test", startLimitMinutes = 0),
                    DownloadClientSettings(DownloadClientType.QBITTORRENT, "Name", url = "http://client.test", stalledLimitSeconds = 29),
                ).forEach { settings ->
                    withClue(settings) {
                        listOf("", "/check").forEach { path ->
                            send(admin, HttpMethod.Post, path, DownloadClientBody(settings, PASSWORD)).status shouldBe
                                HttpStatusCode.UnprocessableEntity
                        }
                    }
                }
                findAll(admin).shouldBeEmpty()
            }
        }

        test("each type has the limits that do something for it") {
            integrationTest(downloadClients = FakeDownloadClients()) {
                val limits = send(signupAdmin(), HttpMethod.Get).body<DownloadClientsResponse>().limits
                limits.associate { it.type to it.fields.map { field -> field.id to field.min } } shouldBe mapOf(
                    DownloadClientType.QBITTORRENT to listOf("limit.metadata" to "30", "limit.start" to "30", "limit.stalled" to "30"),
                    DownloadClientType.SABNZBD to listOf("limit.stalled" to "30", "limit.start" to "30"),
                )
            }
        }

        test("limits of seconds are kept when an older client saves something else") {
            integrationTest(downloadClients = FakeDownloadClients()) {
                val admin = signupAdmin()
                val id = createDownloadClient(admin, DownloadClientType.QBITTORRENT).id
                val exact = DownloadClientSettings(
                    type = DownloadClientType.QBITTORRENT,
                    name = "Name",
                    url = "http://client.test",
                    metadataLimitSeconds = 30,
                    startLimitSeconds = 90,
                )

                suspend fun save(settings: DownloadClientSettings) =
                    send(admin, HttpMethod.Put, "/$id", DownloadClientBody(settings, PASSWORD))
                        .body<DownloadClientInfo>()
                        .settings
                        .run { listOf(metadataLimitMinutes to metadataLimitSeconds, startLimitMinutes to startLimitSeconds) }
                save(exact) shouldBe listOf(1 to 30, 2 to 90)
                val older = DownloadClientSettings(
                    type = DownloadClientType.QBITTORRENT,
                    name = "Other",
                    url = "http://client.test",
                    metadataLimitMinutes = 1,
                    startLimitMinutes = 3,
                )
                save(older) shouldBe listOf(1 to 30, 3 to 180)
            }
        }

        test("only signed in devices of people who configure the server have access") {
            integrationTest(downloadClients = FakeDownloadClients()) {
                val admin = signupAdmin()
                val id = createDownloadClient(admin, DownloadClientType.QBITTORRENT).id
                val downloader = signup("downloader", createInvite(admin, ContentAccess.All, Permission.ManageTorrents))
                val key = client
                    .request("/api/api-keys") {
                        method = HttpMethod.Post
                        withSession(admin)
                        contentType(ContentType.Application.Json)
                        setBody(CreateApiKeyBody("Script"))
                    }.body<CreateApiKeyResponse>()
                    .key
                val body = DownloadClientBody(settingsOf(), PASSWORD)
                send(downloader, HttpMethod.Get).status shouldBe HttpStatusCode.Forbidden
                send(downloader, HttpMethod.Post, body = body).status shouldBe HttpStatusCode.Forbidden
                send(downloader, HttpMethod.Post, "/check", body).status shouldBe HttpStatusCode.Forbidden
                send(downloader, HttpMethod.Delete, "/$id").status shouldBe HttpStatusCode.Forbidden
                client.get(CLIENTS) { header(API_KEY_HEADER, key) }.status shouldBe HttpStatusCode.Forbidden
                client.get(CLIENTS).status shouldBe HttpStatusCode.Unauthorized
                findAll(admin).single().id shouldBe id
            }
        }

        test("a refused login isn't tried again until the settings are tested or changed") {
            val programs = FakeDownloadClients()
            val program = programs.qBittorrent
            integrationTest(downloadClients = programs) {
                val admin = signupAdmin()
                val wrong = DownloadClientBody(settingsOf(), "wrong password")
                val id = send(admin, HttpMethod.Post, body = wrong).body<DownloadClientInfo>().id
                repeat(3) { findDownloads(admin).clients.single().problem shouldBe ClientDownloadsProblem.LOGIN_REFUSED }
                program.refusedLogins.size shouldBe 1

                // A test always asks.
                check(admin, DownloadClientBody(settingsOf(), id = id)).problem shouldBe ClientDownloadsProblem.LOGIN_REFUSED
                program.refusedLogins.size shouldBe 2

                check(admin, DownloadClientBody(settingsOf(), PASSWORD, id)).isWorking shouldBe true
                // It wasn't saved.
                findDownloads(admin).clients.single().isWorking shouldBe false
                program.refusedLogins.size shouldBe 2
                send(admin, HttpMethod.Put, "/$id", DownloadClientBody(settingsOf(), PASSWORD)).status shouldBe HttpStatusCode.OK
                findDownloads(admin).clients.single().isWorking shouldBe true

                // The client was changed instead of the settings.
                program.problem = DownloadClientProblem.LOGIN_REFUSED
                findDownloads(admin).clients.single().isWorking shouldBe false
                program.problem = null
                findDownloads(admin).clients.single().isWorking shouldBe false
                check(admin, DownloadClientBody(settingsOf(), id = id)).isWorking shouldBe true
                findDownloads(admin).clients.single().isWorking shouldBe true
            }
        }

        test("a test tells about the client, its folder and the libraries") {
            val programs = FakeDownloadClients()
            programs.qBittorrent.status = DownloadClientStatus("5.1.0").apply {
                folder = "/downloads"
                freeBytes = 1_000
                categories = listOf("anystream")
                removesDownloads = true
                warnings = listOf("Something else")
            }
            integrationTest(
                libraryFileTree = """
                    /data
                    └── [Movies]
                """,
                downloadClients = programs,
            ) {
                val admin = signupAdmin()
                val downloads = fs.getPath("/data/downloads").createDirectories()
                eventually(10.seconds) { LibraryDao(db).fetchRootsAndMounts().size shouldBe 1 }

                val unmapped = check(admin, DownloadClientBody(settingsOf(), PASSWORD))
                unmapped.serverFolder.shouldBeNull()
                unmapped.warnings.map { it.kind } shouldContain DownloadClientWarningKind.FOLDER_NOT_FOUND

                val settings = settingsOf(pathMappings = listOf(PathMapping("/downloads", "/data/downloads")))
                val result = check(admin, DownloadClientBody(settings, PASSWORD))
                result.isWorking shouldBe true
                result.version shouldBe "5.1.0"
                result.folder shouldBe "/downloads"
                result.serverFolder shouldBe "/data/downloads"
                result.warnings.map { it.kind } shouldBe listOf(
                    DownloadClientWarningKind.REMOVES_DOWNLOADS,
                    DownloadClientWarningKind.LOW_SPACE,
                    DownloadClientWarningKind.MESSAGE,
                )
                result.warnings.last().message shouldBe "Something else"
                result.libraryFolders.single().run {
                    path shouldBe "/data/Movies"
                    transfer shouldBe FileTransfer.LINK
                }
                downloads.listDirectoryEntries().shouldBeEmpty()
                findAll(admin).shouldBeEmpty()

                programs.qBittorrent.problem = DownloadClientProblem.VERSION_TOO_OLD
                check(admin, DownloadClientBody(settings, PASSWORD)).run {
                    isWorking shouldBe false
                    problem shouldBe ClientDownloadsProblem.VERSION_TOO_OLD
                }
            }
        }

        test("both clients are part of the health of the server") {
            val programs = FakeDownloadClients()
            programs.qBittorrent.status = DownloadClientStatus("5.1.0").apply { folder = "/downloads" }
            integrationTest(downloadClients = programs) {
                fs.getPath("/downloads").createDirectories()
                val admin = signupAdmin()

                suspend fun checks() =
                    client
                        .get("/api/admin/health") { withSession(admin) }
                        .body<List<HealthCheck>>()
                        .filter { "ownload" in it.name }
                checks().shouldBeEmpty()

                createDownloadClient(admin, DownloadClientType.QBITTORRENT)
                checks().map { it.status } shouldBe listOf(HealthStatus.OK, HealthStatus.OK)
                createDownloadClient(admin, DownloadClientType.SABNZBD)
                programs.sabnzbd.problem = DownloadClientProblem.UNREACHABLE
                checks().map { it.name to it.status } shouldBe listOf(
                    "Download client" to HealthStatus.OK,
                    "Download client" to HealthStatus.ERROR,
                    "Download folder" to HealthStatus.OK,
                )
            }
        }

        test("the qBittorrent of the configuration is taken over with its password") {
            val programs = FakeDownloadClients()
            val configured = AnyStreamConfig.QbittorrentCredentials("http://qbittorrent.test:9090/", "admin", PASSWORD)
            integrationTest(qbittorrent = configured, downloadClients = programs) {
                val admin = signupAdmin()
                val taken = findAll(admin).single()
                taken.settings.type shouldBe DownloadClientType.QBITTORRENT
                taken.settings.url shouldBe "http://qbittorrent.test:9090"
                taken.settings.username shouldBe "admin"
                taken.settings.isEnabled shouldBe true
                findDownloads(admin).clients.single().isWorking shouldBe true
                client.get("/api/settings") { withSession(admin) }.bodyAsText() shouldNotContain CONFIGURATION_TAKEN_OVER_SETTING
                client.get("/api/settings") { withSession(admin) }.bodyAsText() shouldNotContain USENET_LIMITS_SETTING
            }
        }

        test("the configuration is only taken over once, and not when there is a qBittorrent already") {
            val configured = AnyStreamConfig.QbittorrentCredentials("http://qbittorrent.test", "admin", PASSWORD)
            integrationTest(
                qbittorrent = configured,
                downloadClients = FakeDownloadClients(),
                prepare = { db ->
                    db.execute(
                        "INSERT INTO setting (key, value, type, tier, category, title, description, default_value, updated_at) " +
                            "VALUES (?, 'true', 'bool', 'advanced', 'downloads', '', '', 'false', 0)",
                        CONFIGURATION_TAKEN_OVER_SETTING,
                    )
                },
            ) {
                findAll(signupAdmin()).shouldBeEmpty()
            }

            integrationTest(
                qbittorrent = configured,
                downloadClients = FakeDownloadClients(),
                prepare = { DownloadClientDao(it).save(storedClient(secret = null)) },
            ) {
                findAll(signupAdmin()).single().settings.name shouldBe "Present"
            }
        }

        test("a password from another server has to be entered again, and isn't tried") {
            val programs = FakeDownloadClients()
            integrationTest(downloadClients = programs, prepare = { DownloadClientDao(it).save(storedClient(secret = "AAAA")) }) {
                val admin = signupAdmin()
                findAll(admin).single().run {
                    hasSecret shouldBe true
                    needsSecret shouldBe true
                }
                findDownloads(admin).clients.single().problem shouldBe ClientDownloadsProblem.LOGIN_REFUSED
                programs.qBittorrent.configs.shouldBeEmpty()
            }
        }
    })

private fun storedClient(secret: String?) =
    DownloadClientRow(
        id = DownloadClientId("present"),
        type = DownloadClientType.QBITTORRENT,
        protocol = DownloadProtocol.TORRENT,
        name = "Present",
        isEnabled = true,
        url = "http://present.test",
        username = "admin",
        secret = secret,
        category = "anystream",
        folder = null,
        pathMappings = "[]",
        ratioGoal = null,
        seedMinutesGoal = null,
        seeds = true,
        seedsPrivate = true,
        metadataLimitMinutes = 30.0,
        startLimitMinutes = 360.0,
        stalledLimitMinutes = 1440.0,
        removesFinished = true,
        createdAt = Clock.System.now(),
    )
