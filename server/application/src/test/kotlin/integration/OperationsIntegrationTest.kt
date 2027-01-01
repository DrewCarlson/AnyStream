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

import anystream.db.withSuffix
import anystream.models.InviteCode
import anystream.models.Permission
import anystream.models.api.BackupReason
import anystream.models.api.BackupsResponse
import anystream.models.api.CreateUserBody
import anystream.models.api.DatabaseBackup
import anystream.models.api.HealthCheck
import anystream.models.api.HealthStatus
import anystream.models.api.ServerLogEntry
import anystream.models.api.ServerTask
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import org.slf4j.LoggerFactory
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.getPosixFilePermissions
import kotlin.io.path.readBytes
import kotlin.io.path.setPosixFilePermissions
import kotlin.io.path.writeText

private const val BACKUPS = "/api/admin/backups"

class OperationsIntegrationTest :
    FunSpec({
        test("administrators create, download, restore and delete backups") {
            integrationTest {
                val admin = signupAdmin()
                val backup = client.post(BACKUPS) { withSession(admin) }.body<DatabaseBackup>()
                backup.reason shouldBe BackupReason.MANUAL
                val response = client.get(BACKUPS) { withSession(admin) }.body<BackupsResponse>()
                response.backups shouldBe listOf(backup)
                val folder = Path(response.folder)

                client.get("$BACKUPS/${backup.name}") { withSession(admin) }.run {
                    bodyAsBytes() shouldBe folder.resolve(backup.name).readBytes()
                    headers[HttpHeaders.ContentDisposition].orEmpty() shouldContain backup.name
                    (admin in bodyAsBytes().toString(Charsets.ISO_8859_1)) shouldBe false
                }

                val prepared = folder.resolveSibling("anystream.db").withSuffix(".restore")
                client.post("$BACKUPS/${backup.name}/restore") { withSession(admin) }.status shouldBe HttpStatusCode.OK
                prepared.exists() shouldBe true
                client.get(BACKUPS) { withSession(admin) }.body<BackupsResponse>().preparedRestore shouldBe backup.name
                client.delete("$BACKUPS/restore") { withSession(admin) }.status shouldBe HttpStatusCode.OK
                prepared.exists() shouldBe false

                folder.resolve("broken.db").writeText("no database")
                client.post("$BACKUPS/broken.db/restore") { withSession(admin) }.run {
                    status shouldBe HttpStatusCode.UnprocessableEntity
                    bodyAsText() shouldContain "damaged"
                }

                listOf("unknown.db", "..%2Fanystream.db").forEach { name ->
                    client.get("$BACKUPS/$name") { withSession(admin) }.status shouldBe HttpStatusCode.NotFound
                    client.delete("$BACKUPS/$name") { withSession(admin) }.status shouldBe HttpStatusCode.NotFound
                    client.post("$BACKUPS/$name/restore") { withSession(admin) }.status shouldBe HttpStatusCode.NotFound
                }
                listOf(backup.name, "broken.db").forEach {
                    client.delete("$BACKUPS/$it") { withSession(admin) }.status shouldBe HttpStatusCode.OK
                }
                client
                    .get(BACKUPS) { withSession(admin) }
                    .body<BackupsResponse>()
                    .backups
                    .shouldBeEmpty()
            }
        }

        test("only administrators get backups, and only who configures the server the rest") {
            integrationTest {
                val admin = signupAdmin()

                suspend fun signup(
                    name: String,
                    permission: Permission,
                ): String {
                    val invite = client
                        .post("/api/users/invite") {
                            withSession(admin)
                            contentType(ContentType.Application.Json)
                            setBody(setOf(permission))
                        }.body<InviteCode>()
                    val response = client.post("/api/users") {
                        contentType(ContentType.Application.Json)
                        setBody(CreateUserBody(name, "supersecret", invite.secret))
                    }
                    return checkNotNull(response.headers[IntegrationTestScope.SESSION_HEADER])
                }
                val viewer = signup("viewer", Permission.ViewCollection)
                val operator = signup("operator", Permission.ConfigureSystem)
                val backup = client.post(BACKUPS) { withSession(admin) }.body<DatabaseBackup>().name

                suspend fun status(
                    method: HttpMethod,
                    path: String,
                    session: String?,
                ) = client
                    .request(path) {
                        this.method = method
                        session?.let { withSession(it) }
                    }.status

                listOf(
                    HttpMethod.Get to BACKUPS,
                    HttpMethod.Post to BACKUPS,
                    HttpMethod.Get to "$BACKUPS/$backup",
                    HttpMethod.Delete to "$BACKUPS/$backup",
                    HttpMethod.Post to "$BACKUPS/$backup/restore",
                    HttpMethod.Delete to "$BACKUPS/restore",
                    HttpMethod.Get to "/api/admin/plugins",
                    HttpMethod.Post to "/api/admin/plugins/reload",
                    HttpMethod.Put to "/api/admin/plugins/org.example.test",
                ).forEach { (method, path) ->
                    status(method, path, null) shouldBe HttpStatusCode.Unauthorized
                    status(method, path, viewer) shouldBe HttpStatusCode.Forbidden
                    status(method, path, operator) shouldBe HttpStatusCode.Forbidden
                }
                listOf(
                    HttpMethod.Get to "/api/admin/health",
                    HttpMethod.Get to "/api/admin/logs",
                    HttpMethod.Get to "/api/admin/playback-sessions",
                    HttpMethod.Get to "/api/admin/tasks",
                    HttpMethod.Post to "/api/admin/tasks/metadata/start",
                ).forEach { (method, path) ->
                    status(method, path, null) shouldBe HttpStatusCode.Unauthorized
                    status(method, path, viewer) shouldBe HttpStatusCode.Forbidden
                    status(method, path, operator).value / 100 shouldBe 2
                }
            }
        }

        test("the health tells what is wrong, without a login only that the server works") {
            integrationTest(libraryFileTree = "/media\n└── [Movies]/Memento (2000)/Memento (2000).mkv") {
                client.get("/api/health").run {
                    status shouldBe HttpStatusCode.OK
                    bodyAsText() shouldBe "OK"
                }
                val admin = signupAdmin()
                val checks = client.get("/api/admin/health") { withSession(admin) }.body<List<HealthCheck>>()
                val states = checks.associate { it.name to it.status }
                states["Database"] shouldBe HealthStatus.OK
                states["FFmpeg"] shouldBe HealthStatus.ERROR
                states["Library folder"] shouldBe HealthStatus.OK
                states["Backups"] shouldBe HealthStatus.OK
            }
        }

        test("backups that fail are explained") {
            integrationTest {
                val admin = signupAdmin()

                suspend fun health() =
                    client
                        .get("/api/admin/health") { withSession(admin) }
                        .body<List<HealthCheck>>()
                        .single { it.name == "Backups" }

                suspend fun runTask() {
                    client.post("/api/admin/tasks/backup/start") { withSession(admin) }.status shouldBe HttpStatusCode.Accepted
                    awaitValue("the backup") {
                        client
                            .get("/api/admin/tasks") { withSession(admin) }
                            .body<List<ServerTask>>()
                            .single { it.id == "backup" }
                            .takeIf { !it.isRunning }
                    }
                }
                val folder = Path(client.get(BACKUPS) { withSession(admin) }.body<BackupsResponse>().folder).createDirectories()

                // The clock was wrong once.
                folder.resolve("anystream_9000-02-03_04-05-06_scheduled.db").writeText("")
                folder.resolve("copied.db").writeText("")
                health().message shouldBe "No backups yet"

                val permissions = folder.getPosixFilePermissions()
                folder.setPosixFilePermissions(PosixFilePermissions.fromString("r-xr-xr-x"))
                try {
                    client.post(BACKUPS) { withSession(admin) }.run {
                        status shouldBe HttpStatusCode.UnprocessableEntity
                        bodyAsText() shouldContain "Couldn't write"
                    }
                    client.delete("$BACKUPS/copied.db") { withSession(admin) }.status shouldBe HttpStatusCode.UnprocessableEntity
                    runTask()
                    health().run {
                        status shouldBe HealthStatus.ERROR
                        message shouldContain "$folder"
                    }
                } finally {
                    folder.setPosixFilePermissions(permissions)
                }
                runTask()
                health().message shouldBe "Up to date"
            }
        }

        test("tasks run when they are started") {
            integrationTest {
                val admin = signupAdmin()

                suspend fun tasks() = client.get("/api/admin/tasks") { withSession(admin) }.body<List<ServerTask>>().associateBy { it.id }
                tasks().keys shouldBe
                    setOf("backup", "libraries", "metadata", "subtitles", "markers", "previews", "loudness", "podcasts") +
                    setOf("unused-files", "recycle-bin", "releases", "wanted", "library-channels")
                tasks().getValue("backup").run {
                    lastStartedAt.shouldBeNull()
                    nextStartAt.shouldNotBeNull()
                }
                client.post("/api/admin/tasks/unknown/start") { withSession(admin) }.status shouldBe HttpStatusCode.NotFound
                client.post("/api/admin/tasks/backup/start") { withSession(admin) }.status shouldBe HttpStatusCode.Accepted
                awaitValue("the backup") { tasks().getValue("backup").takeIf { it.lastDuration != null } }.problem.shouldBeNull()
                client
                    .get(BACKUPS) { withSession(admin) }
                    .body<BackupsResponse>()
                    .backups
                    .single()
                    .reason shouldBe BackupReason.SCHEDULED
            }
        }

        test("logs are shown without secrets") {
            integrationTest {
                val admin = signupAdmin()
                val logger = LoggerFactory.getLogger("anystream.OperationsTest")
                logger.info("Session {} started", admin)
                logger.warn("Broken", IllegalStateException("token=$admin"))

                suspend fun logs(query: String) = client.get("/api/admin/logs?$query") { withSession(admin) }.body<List<ServerLogEntry>>()
                val entries = logs("").filter { it.logger == "OperationsTest" }
                entries.map { it.message } shouldBe listOf("Session *** started", "Broken")
                entries.last().stackTrace.orEmpty() shouldNotContain admin
                val problems = logs("onlyProblems=true").map { it.message }
                problems shouldContain "Broken"
                problems.count { it.startsWith("Nobody has signed up yet") } shouldBe 1
                logs("after=${entries.last().id}").none { it.logger == "OperationsTest" } shouldBe true
            }
        }
    })
