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
import anystream.models.api.OidcLoginError
import anystream.service.user.codeChallengeOf
import anystream.service.user.createCodeVerifier
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.content.OutgoingContent
import io.ktor.http.contentType
import io.ktor.http.headersOf
import io.ktor.http.parseUrlEncodedParameters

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

/** [PROVIDER] with another answer for [path]. */
private fun providerWith(
    path: String,
    body: String,
    status: HttpStatusCode = HttpStatusCode.OK,
): ExternalHttpHandler =
    { request ->
        if (request.url.encodedPath == path) {
            respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
        } else {
            PROVIDER(request)
        }
    }

class OidcIntegrationTest :
    FunSpec({
        fun IntegrationTestScope.newBrowser(): HttpClient =
            client.config {
                followRedirects = false
                install(HttpCookies)
            }

        /** Start a login and return where the provider is asked. */
        suspend fun startAtProvider(
            browser: HttpClient,
            redirectUrl: String?,
            codeChallenge: String? = null,
            redirectsErrors: Boolean = false,
        ): Url {
            val toStart = browser.get("/api/users/oidc/login") {
                parameter("redirect_url", redirectUrl)
                parameter("code_challenge", codeChallenge)
                if (redirectsErrors) parameter("error_redirect", true)
            }
            val toProvider = browser.get(toStart.headers[HttpHeaders.Location].shouldNotBeNull())
            return Url(toProvider.headers[HttpHeaders.Location].shouldNotBeNull())
        }

        /** Start a login and return its state, which the provider sends back. */
        suspend fun start(
            browser: HttpClient,
            redirectUrl: String?,
            codeChallenge: String? = null,
        ): String = startAtProvider(browser, redirectUrl, codeChallenge).parameters["state"].shouldNotBeNull()

        suspend fun finish(
            browser: HttpClient,
            state: String,
        ): HttpResponse =
            browser.get("/api/users/oidc/callback") {
                parameter("code", "provider-code")
                parameter("state", state)
            }

        /** Log in at the provider and return AnyStream's response to its callback. */
        suspend fun login(
            browser: HttpClient,
            redirectUrl: String?,
            codeChallenge: String? = null,
        ): HttpResponse = finish(browser, start(browser, redirectUrl, codeChallenge))

        /** What an app gets for a login that the provider ended with [callback]. */
        suspend fun IntegrationTestScope.failedLogin(callback: String): String {
            val browser = newBrowser()
            val state = startAtProvider(browser, "anystream://auth/callback", redirectsErrors = true).parameters["state"]
            val response = browser.get("/api/users/oidc/callback?state=$state&$callback")
            response.status shouldBe HttpStatusCode.Found
            // It can't be used again.
            browser.get("/api/users/oidc/callback?state=$state&$callback").status shouldBe HttpStatusCode.BadRequest
            return response.headers[HttpHeaders.Location].shouldNotBeNull()
        }

        fun callbackOf(error: OidcLoginError) = "anystream://auth/callback?error=${error.code}"

        test("the redirect carries a single-use code instead of the session token") {
            integrationTest(oidc = OIDC, httpHandler = PROVIDER) {
                val browser = newBrowser()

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

        test("another app that catches the address of an app can't use its code") {
            integrationTest(oidc = OIDC, httpHandler = PROVIDER) {
                val browser = newBrowser()
                val verifier = createCodeVerifier()

                suspend fun exchange(codeVerifier: String?): HttpStatusCode {
                    val callback = login(browser, "anystream://auth/callback", codeChallengeOf(verifier))
                    val code = Url(callback.headers[HttpHeaders.Location].shouldNotBeNull()).parameters["code"].shouldNotBeNull()
                    return client
                        .post("/api/users/session/oidc") {
                            contentType(ContentType.Application.Json)
                            setBody(CreateOidcSessionBody(code, codeVerifier))
                        }.status
                }
                exchange(null) shouldBe HttpStatusCode.Forbidden
                exchange(createCodeVerifier()) shouldBe HttpStatusCode.Forbidden
                exchange(verifier) shouldBe HttpStatusCode.OK
            }
        }

        test("the server proves to the provider that it started the login") {
            val verifiers = mutableListOf<String?>()
            val provider: ExternalHttpHandler = { request ->
                if (request.url.encodedPath == "/token") {
                    verifiers += (request.body as OutgoingContent.ByteArrayContent)
                        .bytes()
                        .decodeToString()
                        .parseUrlEncodedParameters()["code_verifier"]
                }
                PROVIDER(request)
            }
            integrationTest(oidc = OIDC, httpHandler = provider) {
                val browser = newBrowser()
                val appChallenge = codeChallengeOf(createCodeVerifier())
                val toProvider = startAtProvider(browser, "anystream://auth/callback", appChallenge).parameters

                toProvider["code_challenge_method"] shouldBe "S256"
                toProvider["code_challenge"] shouldNotBe appChallenge
                finish(browser, toProvider["state"].shouldNotBeNull()).status shouldBe HttpStatusCode.Found
                codeChallengeOf(verifiers.single().shouldNotBeNull()) shouldBe toProvider["code_challenge"]

                finish(browser, "unknown").status shouldBe HttpStatusCode.BadRequest
                verifiers.size shouldBe 1
            }
        }

        test("a provider that starts after the server can be used") {
            var isUp = false
            val lateProvider: ExternalHttpHandler = { request ->
                if (isUp) PROVIDER(request) else respondError(HttpStatusCode.ServiceUnavailable)
            }
            integrationTest(oidc = OIDC, httpHandler = lateProvider) {
                val browser = newBrowser()
                val refused = browser.get("/api/users/oidc/start")
                refused.status shouldBe HttpStatusCode.BadGateway
                refused.bodyAsText() shouldContain OidcLoginError.PROVIDER_UNAVAILABLE.message
                browser
                    .get("/api/users/oidc/start?redirect_url=anystream://auth/callback&error_redirect=true")
                    .headers[HttpHeaders.Location] shouldBe callbackOf(OidcLoginError.PROVIDER_UNAVAILABLE)
                browser
                    .get("/api/users/oidc/start?redirect_url=https://evil.example/&error_redirect=true")
                    .headers[HttpHeaders.Location]
                    .shouldBeNull()
                isUp = true
                login(browser, null).status shouldBe HttpStatusCode.Found
            }
        }

        test("an app is told that the provider ended a login, without the text of the provider") {
            integrationTest(oidc = OIDC, httpHandler = PROVIDER) {
                failedLogin("error=access_denied&error_description=Call+this+number") shouldBe callbackOf(OidcLoginError.CANCELLED)
                failedLogin("error=invalid_scope&error_description=details") shouldBe callbackOf(OidcLoginError.PROVIDER_UNAVAILABLE)
            }
        }

        listOf(
            "refuses this server" to providerWith("/token", """{"error":"invalid_client"}""", HttpStatusCode.Unauthorized),
            "refuses the code" to providerWith("/token", """{"error":"invalid_grant"}""", HttpStatusCode.BadRequest),
            "doesn't tell who the user is" to providerWith("/userinfo", "{}"),
            "refuses to tell who the user is" to providerWith("/userinfo", "{}", HttpStatusCode.Forbidden),
        ).forEach { (problem, provider) ->
            test("an app is told when the provider $problem") {
                integrationTest(oidc = OIDC, httpHandler = provider) {
                    failedLogin("code=provider-code") shouldBe callbackOf(OidcLoginError.PROVIDER_UNAVAILABLE)
                }
            }
        }

        test("an app is told that the user has no access, older ones show a page") {
            val provider = providerWith("/userinfo", """{"sub":"subject","preferred_username":"user","groups":["other"]}""")
            integrationTest(oidc = OIDC, httpHandler = provider) {
                failedLogin("code=provider-code") shouldBe callbackOf(OidcLoginError.NOT_ALLOWED)

                val page = login(newBrowser(), "anystream://auth/callback")
                page.status shouldBe HttpStatusCode.Forbidden
                page.bodyAsText() shouldContain OidcLoginError.NOT_ALLOWED.message
            }
        }

        test("a page for an unknown login doesn't show the text of its address") {
            integrationTest(oidc = OIDC, httpHandler = PROVIDER) {
                val response = client.get("/api/users/oidc/callback?state=unknown&error=details&error_description=details")
                response.status shouldBe HttpStatusCode.BadRequest
                val page = response.bodyAsText()
                page shouldContain OidcLoginError.EXPIRED.message
                page shouldNotContain "details"
            }
        }

        test("an untrusted redirect url is ignored") {
            integrationTest(oidc = OIDC, httpHandler = PROVIDER) {
                val callback = login(newBrowser(), "https://evil.example/steal")

                callback.headers[HttpHeaders.Location] shouldBe "/"
            }
        }

        test("a callback without a pending login is rejected") {
            integrationTest(oidc = OIDC, httpHandler = PROVIDER) {
                val response = client.get("/api/users/oidc/callback?code=provider-code&state=unknown")

                response.status shouldBe HttpStatusCode.BadRequest
            }
        }

        test("only the browser that started a login can finish it, and only once") {
            integrationTest(oidc = OIDC, httpHandler = PROVIDER) {
                val browser = newBrowser()
                val state = start(browser, "anystream://auth/callback")

                val other = newBrowser()
                finish(other, state).status shouldBe HttpStatusCode.BadRequest
                start(other, null)
                finish(other, state).status shouldBe HttpStatusCode.BadRequest
                db.fetchCount(db.selectFrom("user")) shouldBe 0

                finish(browser, state).status shouldBe HttpStatusCode.Found
                finish(browser, state).status shouldBe HttpStatusCode.BadRequest
            }
        }

        test("a login continues at the address that the provider returns to") {
            integrationTest(oidc = OIDC, httpHandler = PROVIDER, baseUrl = "https://stream.test") {
                val browser = client.config { followRedirects = false }
                val toStart = browser.get("/api/users/oidc/login?redirect_url=anystream://auth/callback")
                val start = Url(toStart.headers[HttpHeaders.Location].shouldNotBeNull())
                start.toString().substringBefore('?') shouldBe "https://stream.test/api/users/oidc/start"
                start.parameters["redirect_url"] shouldBe "anystream://auth/callback"

                val cookie = browser.get(start.encodedPathAndQuery).headers[HttpHeaders.SetCookie].shouldNotBeNull()
                listOf("Path=/api/users/oidc/callback", "Secure", "HttpOnly", "SameSite=Lax").forEach { cookie shouldContain it }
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
                listOf("https://evil.example/", "//evil.example/", "/\\evil.example/", "/\t/evil.example/").forEach {
                    adopt(it).status shouldBe HttpStatusCode.BadRequest
                }
            }
        }
    })
