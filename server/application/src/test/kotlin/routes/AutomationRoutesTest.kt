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
package anystream.routes

import anystream.acquisition.automation.AutomationState
import anystream.configureEngine
import anystream.data.UserLogin
import anystream.data.UserSession
import anystream.db.ACQUISITION_TIME
import anystream.db.ApiKeyDao
import anystream.db.SessionsDao
import anystream.db.TestLibrary
import anystream.db.UserAccessDao
import anystream.db.UserDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.json
import anystream.models.AutomationMode
import anystream.models.Permission
import anystream.models.api.API_KEY_HEADER
import anystream.models.api.AutomationInfo
import anystream.models.api.AutomationPreview
import anystream.models.api.PauseAutomationBody
import anystream.models.api.UpdateAutomationBody
import anystream.service.acquisition.AutomationOverview
import anystream.service.acquisition.WantedLists
import anystream.service.user.ApiKeys
import anystream.util.SqlSessionStorage
import anystream.util.headerOrQuery
import anystream.util.users
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.sessions.Sessions
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.confirmVerified
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import org.drewcarlson.ktor.permissions.PermissionAuthorization
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation as ClientContentNegotiation

class AutomationRoutesTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val sessions by bindForTest({ SqlSessionStorage(SessionsDao(db), CoroutineScope(EmptyCoroutineContext)) })

        class TestServer(
            val port: Int,
            val client: HttpClient,
            val session: String,
            val key: String,
            val automation: AutomationState,
        ) {
            suspend fun send(
                method: HttpMethod,
                path: String = "",
                body: Any? = null,
                usesKey: Boolean = false,
            ): HttpResponse =
                client.request("http://127.0.0.1:$port/api/automation$path") {
                    this.method = method
                    if (usesKey) header(API_KEY_HEADER, key) else header(UserSession.KEY, session)
                    if (body != null) {
                        contentType(ContentType.Application.Json)
                        setBody(body)
                    }
                }
        }

        suspend fun withServer(
            permissions: Set<Permission>,
            block: suspend TestServer.() -> Unit,
        ) {
            val user = library.addUser("user")
            UserDao(db).replacePermissions(user, permissions)
            val login = UserLogin(checkNotNull(UserDao(db).fetchUser(user)), permissions)
            val session = checkNotNull(sessions.create(login, device = null)).value
            val apiKeys = ApiKeys(ApiKeyDao(db), UserDao(db), CoroutineScope(EmptyCoroutineContext))
            val (key) = apiKeys.create(UserSession(user, permissions), "Script", isReadOnly = false, expiresAt = null)
            val automation = mockk<AutomationState>(relaxUnitFun = true)
            val overview = mockk<AutomationOverview> { coEvery { describe(any()) } returns AutomationInfo(AutomationMode.SUGGEST) }
            val lists = mockk<WantedLists> { coEvery { preview(any()) } returns AutomationPreview(missingCount = 3) }
            val clock = object : Clock {
                override fun now(): Instant = ACQUISITION_TIME
            }
            val server = embeddedServer(Netty, configure = { configureEngine("127.0.0.1", 0) }) {
                install(ContentNegotiation) { json(json) }
                install(Authentication) {
                    users(apiKeys, sessions)
                }
                install(Sessions) {
                    headerOrQuery(UserSession.KEY, sessions, SqlSessionStorage.Serializer) { error("Not created here") }
                }
                install(PermissionAuthorization) {
                    global(Permission.Global)
                    extract { (it as UserSession).permissions }
                }
                routing {
                    route("/api") { AutomationRoutes(automation, overview, lists, UserAccessDao(db), clock).init(this) }
                }
            }.start()
            try {
                val port = server.engine
                    .resolvedConnectors()
                    .single()
                    .port
                HttpClient(CIO) { install(ClientContentNegotiation) { json(json) } }.use { client ->
                    TestServer(port, client, session, key, automation).block()
                }
            } finally {
                server.stop()
            }
        }

        test("whoever manages downloads can pause them, but not turn them on") {
            withServer(setOf(Permission.ManageTorrents)) {
                send(HttpMethod.Get).body<AutomationInfo>().mode shouldBe AutomationMode.SUGGEST
                val resumeAt = ACQUISITION_TIME + 1.hours
                send(HttpMethod.Post, "/pause", PauseAutomationBody(resumeAt)).status shouldBe HttpStatusCode.OK
                send(HttpMethod.Post, "/resume").status shouldBe HttpStatusCode.OK
                send(HttpMethod.Put, body = UpdateAutomationBody(AutomationMode.ON)).status shouldBe HttpStatusCode.Forbidden
                send(HttpMethod.Get, "/preview").status shouldBe HttpStatusCode.Forbidden
                coVerify(exactly = 1) { automation.pause(resumeAt, any()) }
                coVerify(exactly = 1) { automation.resume() }
                confirmVerified(automation)
            }
        }

        test("a pause can't have ended already") {
            withServer(setOf(Permission.ManageTorrents)) {
                send(HttpMethod.Post, "/pause", PauseAutomationBody(ACQUISITION_TIME)).status shouldBe HttpStatusCode.UnprocessableEntity
                confirmVerified(automation)
            }
        }

        test("those who configure the server see what would happen, and change the mode") {
            withServer(setOf(Permission.ConfigureSystem)) {
                send(HttpMethod.Get).body<AutomationInfo>().mode shouldBe AutomationMode.SUGGEST
                send(HttpMethod.Post, "/resume").status shouldBe HttpStatusCode.Forbidden
                send(HttpMethod.Get, "/preview").body<AutomationPreview>().missingCount shouldBe 3
                send(HttpMethod.Put, body = UpdateAutomationBody(mode = null)).status shouldBe HttpStatusCode.UnprocessableEntity
                send(HttpMethod.Put, body = UpdateAutomationBody(AutomationMode.ON)).status shouldBe HttpStatusCode.OK
                coVerify(exactly = 1) { automation.setMode(AutomationMode.ON, includesMissing = false) }
                confirmVerified(automation)
            }
        }

        test("an API key can neither turn them on nor see what that would do") {
            withServer(setOf(Permission.Global)) {
                send(HttpMethod.Get, usesKey = true).status shouldBe HttpStatusCode.OK
                send(HttpMethod.Get, "/preview", usesKey = true).status shouldBe HttpStatusCode.Forbidden
                val body = UpdateAutomationBody(AutomationMode.ON)
                send(HttpMethod.Put, body = body, usesKey = true).status shouldBe HttpStatusCode.Forbidden
                confirmVerified(automation)
            }
        }

        test("others get nothing") {
            withServer(setOf(Permission.ViewCollection)) {
                send(HttpMethod.Get).status shouldBe HttpStatusCode.Forbidden
                send(HttpMethod.Post, "/pause", PauseAutomationBody()).status shouldBe HttpStatusCode.Forbidden
                send(HttpMethod.Put, body = UpdateAutomationBody(AutomationMode.ON)).status shouldBe HttpStatusCode.Forbidden
                confirmVerified(automation)
            }
        }
    })
