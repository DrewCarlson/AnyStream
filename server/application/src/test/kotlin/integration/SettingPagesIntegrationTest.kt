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

import anystream.models.Permission
import anystream.models.api.CreateApiKeyBody
import anystream.models.api.CreateApiKeyResponse
import anystream.models.api.SettingActionRequest
import anystream.models.api.SettingActionResult
import anystream.models.api.SettingChange
import anystream.models.api.SettingChanges
import anystream.models.api.SettingPages
import anystream.models.api.SettingProblemReason
import anystream.models.api.SettingRejection
import anystream.models.api.SettingUpdateRequest
import anystream.models.api.SettingValues
import anystream.models.api.SettingView
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.call.body
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.contentType
import kotlinx.serialization.json.Json

/** Settings that the recorded answers don't have yet. */
private val ADDED_LATER = setOf(
    "downloads.automatic_at_once",
    "downloads.keep_free",
    "hardware.efficient_codecs",
    "requests.mode",
    "users.finding",
)

private const val PAGES = "/api/settings/pages"
private const val VALUES = "/api/settings/values"

/** Clients don't store longer texts. */
private const val MAX_STORED_LENGTH = 200_000

class SettingPagesIntegrationTest :
    FunSpec({
        suspend fun IntegrationTestScope.getPages(session: String): SettingPages = client.get(PAGES) { withSession(session) }.body()

        suspend fun IntegrationTestScope.getValues(session: String): SettingValues = client.get(VALUES) { withSession(session) }.body()

        suspend fun IntegrationTestScope.save(
            session: String,
            vararg changes: SettingChange,
        ): HttpResponse =
            client.put(VALUES) {
                withSession(session)
                contentType(ContentType.Application.Json)
                setBody(SettingChanges(changes.toList()))
            }

        fun SettingPages.groups() = sections.flatMap { it.pages }.flatMap { page -> page.groups.map { "${page.id}/${it.id}" } }

        test("everybody only gets the pages, settings and values that they may use") {
            integrationTest {
                val admin = signupAdmin()
                val configure = signupInvited(admin, "configure", Permission.ConfigureSystem)
                val manager = signupInvited(admin, "manager", Permission.ManageCollection)
                val viewer = signupInvited(admin, "viewer", Permission.ViewCollection)

                client.get(PAGES).status shouldBe HttpStatusCode.Unauthorized
                client.get(VALUES).status shouldBe HttpStatusCode.Unauthorized

                getPages(viewer).sections.map { it.id } shouldContainExactly listOf("you", "end")
                getValues(viewer).values shouldBe emptyMap()
                getPages(manager)
                    .sections
                    .single { it.id == "server" }
                    .pages
                    .flatMap { page -> page.groups.map { page.id to it.screen } } shouldContainExactly
                    listOf("overview" to "overview", "libraries" to "libraries")
                getValues(manager).values shouldBe emptyMap()

                val all = getPages(admin)
                all.sections
                    .single { it.id == "server" }
                    .pages
                    .map { it.id } shouldContainExactly
                    listOf(
                        "overview",
                        "statistics",
                        "libraries",
                        "metadata",
                        "downloads",
                        "transcoding",
                        "network",
                        "users",
                        "integrations",
                        "backups",
                    )
                val configured = getPages(configure)
                (all.groups() - configured.groups().toSet()) shouldContainExactly
                    listOf("statistics/statistics", "users/users", "integrations/plugins") +
                    listOf("backups/backups", "backups/import", "backups/program-imports")
                // The users themselves stay with administrators.
                configured.sections
                    .flatMap { it.pages }
                    .single { it.id == "users" }
                    .groups
                    .map { it.id } shouldBe listOf("users.households")
                val fields = configured.sections
                    .flatMap { it.pages }
                    .flatMap { it.groups }
                    .flatMap { it.fields }
                getValues(configure).values.keys shouldBe fields.map { it.id }.toSet()
                getValues(admin).values.keys shouldBe fields.map { it.id }.toSet()

                listOf(viewer, manager).forEach { session ->
                    save(session, SettingChange("backups.kept", "3")).status shouldBe HttpStatusCode.Forbidden
                    client.get("/api/settings") { withSession(session) }.status shouldBe HttpStatusCode.Forbidden
                    client
                        .post("/api/settings/actions/lastfm.test") {
                            withSession(session)
                            contentType(ContentType.Application.Json)
                            setBody(SettingActionRequest())
                        }.status shouldBe HttpStatusCode.Forbidden
                }
                save(configure, SettingChange("backups.kept", "3")).status shouldBe HttpStatusCode.OK
            }
        }

        test("folders of the server can be chosen by those who manage libraries or the server, and nothing else of the libraries") {
            integrationTest {
                val admin = signupAdmin()
                val configure = signupInvited(admin, "configure", Permission.ConfigureSystem)
                val manager = signupInvited(admin, "manager", Permission.ManageCollection)
                val viewer = signupInvited(admin, "viewer", Permission.ViewCollection)
                val libraries = "/api/medialink/libraries"

                suspend fun status(
                    path: String,
                    session: String,
                ) = client.get(path) { withSession(session) }.status
                listOf(admin, configure, manager).forEach { status("$libraries/list-files", it) shouldBe HttpStatusCode.OK }
                status("$libraries/list-files", viewer) shouldBe HttpStatusCode.Forbidden
                client.get("$libraries/list-files").status shouldBe HttpStatusCode.Unauthorized
                listOf(libraries, "/api/medialink").forEach { path ->
                    status(path, manager) shouldBe HttpStatusCode.OK
                    listOf(configure, viewer).forEach { status(path, it) shouldBe HttpStatusCode.Forbidden }
                }
            }
        }

        test("the pages are only sent again when they changed, the values are never stored") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer", Permission.ViewCollection)

                suspend fun request(
                    session: String,
                    tag: String?,
                ) = client.get(PAGES) {
                    withSession(session)
                    if (tag != null) header(HttpHeaders.IfNoneMatch, tag)
                }
                val first = request(admin, null)
                val tag = checkNotNull(first.headers[HttpHeaders.ETag])
                first.bodyAsText().length shouldBeLessThan MAX_STORED_LENGTH
                save(admin, SettingChange("backups.kept", "3")).status shouldBe HttpStatusCode.OK
                request(admin, tag).status shouldBe HttpStatusCode.NotModified
                request(viewer, tag).status shouldBe HttpStatusCode.OK
                client.get(VALUES) { withSession(admin) }.headers[HttpHeaders.CacheControl] shouldBe "private, no-store"
            }
        }

        test("changes are saved together or not at all, and somebody else's aren't lost") {
            integrationTest {
                val admin = signupAdmin()
                val before = getValues(admin).values
                val delay = before.getValue("watcher.debounce_ms")
                delay.text shouldBe "2 seconds"

                val rejected = save(
                    admin,
                    SettingChange("backups.kept", "3"),
                    SettingChange("watcher.debounce_ms", "61"),
                    SettingChange("libraries.trash_days", "many"),
                    SettingChange("cinema.pre_roll_folder", "/missing"),
                    SettingChange("streaming.local_networks", values = listOf("10.0.0.0/8", "nowhere")),
                    SettingChange("jobs.retry_backoff", "30"),
                    SettingChange("nothing", "1"),
                )
                rejected.status shouldBe HttpStatusCode.UnprocessableEntity
                rejected.body<SettingRejection>().problems.associate { it.id to it.reason } shouldBe mapOf(
                    "watcher.debounce_ms" to SettingProblemReason.OUT_OF_RANGE,
                    "libraries.trash_days" to SettingProblemReason.INVALID,
                    "cinema.pre_roll_folder" to SettingProblemReason.NOT_AVAILABLE,
                    "streaming.local_networks" to SettingProblemReason.INVALID,
                    "jobs.retry_backoff" to SettingProblemReason.INVALID,
                    "nothing" to SettingProblemReason.UNKNOWN,
                )
                getValues(admin).values shouldBe before
                save(admin, SettingChange("backups.kept", "3"), SettingChange("backups.kept", "4")).status shouldBe
                    HttpStatusCode.UnprocessableEntity

                val saved = save(
                    admin,
                    SettingChange("watcher.debounce_ms", "2,5", version = delay.version),
                    SettingChange("streaming.remote_max_mbps", "2.5"),
                    SettingChange("jobs.retry_backoff", values = listOf("30", "90")),
                )
                saved.status shouldBe HttpStatusCode.OK
                saved.body<SettingValues>().values.mapValues { it.value.text } shouldBe mapOf(
                    "watcher.debounce_ms" to "2.5 seconds",
                    "streaming.remote_max_mbps" to "2.5 Mbps",
                    "jobs.retry_backoff" to "30 seconds, 90 seconds",
                )
                listOf(
                    "watcher.debounce_ms" to "2500",
                    "streaming.remote_max_mbps" to "2.5",
                    "jobs.retry_backoff" to "\"30s,90s\"",
                ).forEach { (key, value) ->
                    db.fetchValue("SELECT value FROM setting WHERE key = ?", key) shouldBe value
                }

                val changed =
                    save(admin, SettingChange("watcher.debounce_ms", "5", version = delay.version), SettingChange("backups.kept", "3"))
                changed.status shouldBe HttpStatusCode.Conflict
                changed.body<SettingRejection>().run {
                    problems.single().reason shouldBe SettingProblemReason.CHANGED
                    values.getValue("watcher.debounce_ms").value shouldBe "2.5"
                }
                getValues(admin).values.getValue("backups.kept") shouldBe before.getValue("backups.kept")
                // Both wanted the same.
                save(admin, SettingChange("watcher.debounce_ms", "2.5", version = delay.version)).status shouldBe HttpStatusCode.OK
                // Other settings don't matter.
                save(admin, SettingChange("backups.kept", "3", version = before.getValue("backups.kept").version)).status shouldBe
                    HttpStatusCode.OK

                save(admin, SettingChange("watcher.debounce_ms"))
                    .body<SettingValues>()
                    .values.values
                    .single()
                    .value shouldBe "2"
            }
        }

        test("a request that can't be read is refused without repeating it") {
            integrationTest {
                val admin = signupAdmin()
                listOf(VALUES, "/api/settings/scrobbling.lastfm_key").forEach { path ->
                    val response = client.put(path) {
                        withSession(admin)
                        contentType(ContentType.Application.Json)
                        setBody(TextContent("""{"changes":[{"value":"geheim"}]}""", ContentType.Application.Json))
                    }
                    response.status shouldBe HttpStatusCode.BadRequest
                    response.bodyAsText() shouldNotContain "geheim"
                }
            }
        }

        test("a key can read the settings but not change them") {
            integrationTest {
                val admin = signupAdmin()
                val key = client
                    .post("/api/api-keys") {
                        withSession(admin)
                        contentType(ContentType.Application.Json)
                        setBody(CreateApiKeyBody("Script", isReadOnly = false))
                    }.body<CreateApiKeyResponse>()
                    .key
                client.get(PAGES) { bearerAuth(key) }.status shouldBe HttpStatusCode.OK
                client
                    .get(VALUES) { bearerAuth(key) }
                    .body<SettingValues>()
                    .values
                    .isEmpty() shouldBe false
                client
                    .put(VALUES) {
                        bearerAuth(key)
                        contentType(ContentType.Application.Json)
                        setBody(SettingChanges(listOf(SettingChange("backups.kept", "3"))))
                    }.status shouldNotBe HttpStatusCode.OK
                client
                    .post("/api/settings/actions/lastfm.test") {
                        bearerAuth(key)
                        contentType(ContentType.Application.Json)
                        setBody(SettingActionRequest())
                    }.status shouldNotBe HttpStatusCode.OK
                getValues(admin).values.getValue("backups.kept").value shouldBe "7"
            }
        }

        test("only users who can watch can be chosen for DLNA") {
            integrationTest {
                val admin = signupAdmin()
                signupInvited(admin, "kimberly", Permission.ViewCollection)
                signupInvited(admin, "manager", Permission.ManageCollection)
                val value = getValues(admin).values.getValue("dlna")
                value.text shouldBe "Off"
                value.options?.map { it.value } shouldBe listOf("admin", "kimberly")
                save(admin, SettingChange("dlna", "manager")).status shouldBe HttpStatusCode.UnprocessableEntity
                val saved = save(
                    admin,
                    SettingChange("dlna", "kimberly", version = value.version),
                ).body<SettingValues>().values.getValue("dlna")
                saved.value shouldBe "kimberly"
                saved.text shouldBe value.options?.last()?.title
            }
        }

        test("connections are tested with what was entered, and secrets stay on the server") {
            val keys = mutableListOf<String?>()
            integrationTest(
                httpHandler = { request ->
                    when (request.url.host) {
                        "api.opensubtitles.com" -> {
                            keys.add(request.headers["Api-Key"])
                            val isLogin = request.url.encodedPath.endsWith("/login")
                            when {
                                request.headers["Api-Key"] == "wrong-key" -> respond("{}", HttpStatusCode.Forbidden)
                                isLogin -> respond("{}", HttpStatusCode.Unauthorized)
                                else -> respond("""{"data":{}}""")
                            }
                        }

                        "ws.audioscrobbler.com" -> {
                            respond("""{"error":10,"message":"Invalid API key"}""", HttpStatusCode.Forbidden)
                        }

                        "api.trakt.tv" -> {
                            respond("", HttpStatusCode.InternalServerError)
                        }

                        else -> {
                            null
                        }
                    }
                },
            ) {
                val admin = signupAdmin()

                suspend fun test(
                    action: String,
                    vararg values: SettingChange,
                ): SettingActionResult =
                    client
                        .post("/api/settings/actions/$action") {
                            withSession(admin)
                            contentType(ContentType.Application.Json)
                            setBody(SettingActionRequest(values.toList()))
                        }.body()

                fun key(value: String) = SettingChange("subtitles.opensubtitles_key", value)
                test("opensubtitles.test") shouldBe SettingActionResult(false, "Enter an API key first.")
                test("opensubtitles.test", key("wrong-key")) shouldBe SettingActionResult(false, "OpenSubtitles rejected the API key.")
                test("opensubtitles.test", key("right-key")).isSuccessful shouldBe true
                val account = listOf(
                    SettingChange("subtitles.opensubtitles_user", "kim"),
                    SettingChange("subtitles.opensubtitles_password", "wrong-password"),
                )
                test("opensubtitles.test", key("right-key"), *account.toTypedArray()) shouldBe
                    SettingActionResult(false, "OpenSubtitles rejected the username or password.")
                getValues(admin).values.getValue("subtitles.opensubtitles_key").hasValue shouldBe false

                save(admin, key("saved-key")).bodyAsText() shouldNotContain "saved-key"
                keys.clear()
                test("opensubtitles.test").isSuccessful shouldBe true
                keys shouldBe listOf("saved-key")
                client.get(VALUES) { withSession(admin) }.bodyAsText() shouldNotContain "saved-key"

                val lastFm = listOf(SettingChange("scrobbling.lastfm_key", "a"), SettingChange("scrobbling.lastfm_secret", "b"))
                test("lastfm.test", *lastFm.toTypedArray()) shouldBe
                    SettingActionResult(false, "Last.fm rejected the API key or the shared secret.")
                test("trakt.test", SettingChange("scrobbling.trakt_id", "a")) shouldBe
                    SettingActionResult(false, "Couldn't reach Trakt. Try again later.")
            }
        }

        test("older apps get the same answers as before") {
            val lines = checkNotNull(javaClass.getResource("/old-settings.txt")).readText().trimEnd('\n').lines()
            val json = Json { ignoreUnknownKeys = true }
            integrationTest {
                val admin = signupAdmin()

                // Titles and descriptions are allowed to change.
                fun SettingView.compared() =
                    copy(title = "", description = "", updatedAt = 0, constraints = null) to constraints?.let(Json::parseToJsonElement)
                val before = json.decodeFromString<List<SettingView>>(lines.first())
                val now = client.get("/api/settings") { withSession(admin) }.body<List<SettingView>>()
                val (added, known) = now.partition { it.key in ADDED_LATER }
                known.map { it.compared() } shouldBe before.map { it.compared() }
                added.map { it.key }.toSet() shouldBe ADDED_LATER

                lines.drop(1).forEach { line ->
                    val (method, key, value, status, body) = line.split('\t', limit = 5)
                    withClue("$method $key '$value'") {
                        val response = if (method == "PUT") {
                            client.put("/api/settings/$key") {
                                withSession(admin)
                                contentType(ContentType.Application.Json)
                                setBody(SettingUpdateRequest(value))
                            }
                        } else {
                            client.post("/api/settings/$key/reset") { withSession(admin) }
                        }
                        response.status.value shouldBe status.toInt()
                        when (response.status) {
                            HttpStatusCode.OK -> response.body<SettingView>().compared() shouldBe
                                json.decodeFromString<SettingView>(body).compared()

                            HttpStatusCode.BadRequest -> response.bodyAsText() shouldBe body
                        }
                    }
                }
            }
        }
    })
