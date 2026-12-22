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
package anystream.service.user

import anystream.data.UserLogin
import anystream.db.createUserObject
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource

class OidcLoginTest :
    FunSpec({
        val server = "https://stream.example.com"

        test("groups are a list or a single name") {
            fun read(claim: String) = readGroups(Json.parseToJsonElement(claim))
            read("""["a","b"]""") shouldBe listOf("a", "b")
            read(""""a"""") shouldBe listOf("a")
            read("""[{"name":"a"},"b",null]""") shouldBe listOf("b")
            read("""{"name":"a"}""") shouldBe emptyList()
            read("null") shouldBe emptyList()
            readGroups(null) shouldBe emptyList()
        }

        listOf(
            "anystream://auth/callback",
            "https://stream.example.com/login",
            "https://stream.example.com:443/login?a=b",
            "http://127.0.0.1:43210/callback",
            "http://localhost:3000/login",
        ).forEach { url ->
            test("redirect is trusted: $url") { isTrustedRedirect(url, server) shouldBe true }
        }

        listOf(
            "https://evil.example/login",
            "http://stream.example.com/login",
            "https://stream.example.com:8443/login",
            "https://stream.example.com.evil.example/",
            "https://stream.example.com@evil.example/",
            "https://evil.example\\@stream.example.com/",
            "http://127.0.0.1.evil.example/",
            "http://localhost@evil.example/",
            "//evil.example/",
            "javascript:alert(1)",
            "anystream://evil/callback",
            "/login",
            "",
        ).forEach { url ->
            test("redirect is not trusted: '$url'") { isTrustedRedirect(url, server) shouldBe false }
        }

        test("codes work once and expire") {
            val time = TestTimeSource()
            val store = OidcLoginStore(time)
            val login = UserLogin(createUserObject(), emptySet())

            val code = store.createCode(login, codeChallenge = null)
            store.redeemCode(code, codeVerifier = null) shouldBe login
            store.redeemCode(code, codeVerifier = null) shouldBe null

            val expired = store.createCode(login, codeChallenge = null)
            time += 2.minutes
            store.redeemCode(expired, codeVerifier = null) shouldBe null
        }

        test("a code challenge is made as in RFC 7636") {
            codeChallengeOf("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk") shouldBe "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
        }

        test("a code only works with the verifier of its login") {
            val store = OidcLoginStore()
            val login = UserLogin(createUserObject(), emptySet())
            val verifier = createCodeVerifier()
            val challenge = codeChallengeOf(verifier)

            store.redeemCode(store.createCode(login, challenge), verifier) shouldBe login
            listOf(null, "", challenge, createCodeVerifier()).forEach { wrong ->
                val code = store.createCode(login, challenge)
                store.redeemCode(code, wrong) shouldBe null
                store.redeemCode(code, verifier) shouldBe null
            }
            store.redeemCode(store.createCode(login, codeChallenge = null), verifier) shouldBe null
        }

        test("pending logins work once and expire") {
            val time = TestTimeSource()
            val store = OidcLoginStore(time)

            store.start("state", PendingOidcLogin("http://localhost/", codeChallenge = null, codeVerifier = "verifier"))
            store.find("state")?.codeVerifier shouldBe "verifier"
            store.finish("state")?.redirectUrl shouldBe "http://localhost/"
            store.finish("state") shouldBe null

            store.start("expired", PendingOidcLogin(redirectUrl = null, codeChallenge = null, codeVerifier = "verifier"))
            time += 11.minutes
            store.finish("expired") shouldBe null
        }
    })
