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

import anystream.config.AnyStreamConfig
import anystream.integration.IntegrationTestScope.Companion.SESSION_HEADER
import anystream.models.api.CreateOidcSessionBody
import anystream.models.api.CreateSessionResponse
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.headersOf

private val OIDC = AnyStreamConfig.Oidc(
    enable = true,
    provider = AnyStreamConfig.Oidc.Provider(
        name = "idp",
        endpoint = "https://idp.test",
        clientId = "client",
        clientSecret = "secret",
    ),
)

private val PROVIDER: ExternalHttpHandler = { request ->
    val body = when (request.url.encodedPath) {
        "/.well-known/openid-configuration" -> {
            """{"issuer":"https://idp.test","authorization_endpoint":"https://idp.test/authorize",
            "token_endpoint":"https://idp.test/token","userinfo_endpoint":"https://idp.test/userinfo"}"""
        }

        "/token" -> {
            """{"access_token":"access","token_type":"Bearer","expires_in":60}"""
        }

        "/userinfo" -> {
            """{"sub":"subject","preferred_username":"admin","groups":["anystream-admin"]}"""
        }

        else -> {
            null
        }
    }
    body?.takeIf { request.url.host == "idp.test" }?.let {
        respond(it, headers = headersOf(HttpHeaders.ContentType, "application/json"))
    }
}

class OidcIntegrationTest :
    FunSpec({
        /** Log in at the provider and return AnyStream's response to its callback. */
        suspend fun login(
            browser: HttpClient,
            redirectUrl: String?,
        ): HttpResponse {
            val toProvider = browser.get("/api/users/oidc/login") { parameter("redirect_url", redirectUrl) }
            val state = Url(toProvider.headers[HttpHeaders.Location].shouldNotBeNull()).parameters["state"]
            return browser.get("/api/users/oidc/callback") {
                parameter("code", "provider-code")
                parameter("state", state)
            }
        }

        test("the redirect carries a single-use code instead of the session token") {
            integrationTest(oidc = OIDC, httpHandler = PROVIDER) {
                val browser = client.config { followRedirects = false }

                val callback = login(browser, "anystream://auth/callback")

                callback.status shouldBe HttpStatusCode.Found
                callback.headers[SESSION_HEADER].shouldBeNull()
                val redirect = Url(callback.headers[HttpHeaders.Location].shouldNotBeNull())
                redirect.toString().substringBefore('?') shouldBe "anystream://auth/callback"
                redirect.parameters.names() shouldBe setOf("code", "isNewUser")
                redirect.parameters["isNewUser"] shouldBe "true"

                suspend fun exchange() =
                    browser.post("/api/users/session/oidc") {
                        contentType(ContentType.Application.Json)
                        setBody(CreateOidcSessionBody(redirect.parameters["code"].shouldNotBeNull()))
                    }
                val exchanged = exchange()
                exchanged
                    .body<CreateSessionResponse>()
                    .shouldBeInstanceOf<CreateSessionResponse.Success>()
                    .user.username shouldBe "admin"
                val session = exchanged.headers[SESSION_HEADER].shouldNotBeNull()
                browser.get("/api/users") { withSession(session) }.status shouldBe HttpStatusCode.OK
                exchange().status shouldBe HttpStatusCode.Forbidden
            }
        }

        test("an untrusted redirect url is ignored") {
            integrationTest(oidc = OIDC, httpHandler = PROVIDER) {
                val callback = login(client.config { followRedirects = false }, "https://evil.example/steal")

                callback.headers[HttpHeaders.Location] shouldBe "/"
            }
        }

        test("a callback without a pending login is rejected") {
            integrationTest(oidc = OIDC, httpHandler = PROVIDER) {
                val response = client.get("/api/users/oidc/callback?code=provider-code&state=unknown")

                response.status shouldBe HttpStatusCode.BadRequest
            }
        }

        test("adopting a session only redirects to this server") {
            integrationTest {
                val browser = client.config { followRedirects = false }
                val session = signupAdmin()

                suspend fun adopt(redirect: String) =
                    browser.get("/api/users/session/adopt") {
                        parameter(SESSION_HEADER, session)
                        parameter("redirect", redirect)
                    }
                adopt("/library").headers[HttpHeaders.Location] shouldBe "/library"
                listOf("https://evil.example/", "//evil.example/", "/\\evil.example/").forEach {
                    adopt(it).status shouldBe HttpStatusCode.BadRequest
                }
            }
        }
    })
