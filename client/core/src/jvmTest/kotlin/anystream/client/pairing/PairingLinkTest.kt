/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.client.pairing

import anystream.models.api.PairingLink
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

private const val CODE = "0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0"

class PairingLinkTest :
    FunSpec({
        test("a link can be read again, for the web and for the app") {
            listOf("https://media.example.com", "http://192.168.1.5:8888", "http://[fd00::1]:8888").forEach { server ->
                val link = PairingLink(CODE, server)
                PairingLink.parse(link.toWebUrl()) shouldBe link
                PairingLink.parse(link.toAppUrl()) shouldBe link
                PairingLink.findCode(link.toWebUrl()) shouldBe CODE
            }
            PairingLink(CODE, "http://192.168.1.5:8888").toWebUrl() shouldBe "http://192.168.1.5:8888/pair#c=$CODE"
            PairingLink(CODE, "http://192.168.1.5:8888").toAppUrl() shouldBe "anystream://pair?c=$CODE&s=http%3A%2F%2F192.168.1.5%3A8888"
        }

        test("another page can lead to the server of the device") {
            PairingLink.parse("https://links.example/pair#c=$CODE&s=https%3a%2f%2fmedia.example.com") shouldBe
                PairingLink(CODE, "https://media.example.com")
            PairingLink.parse("HTTPS://Media.Example.com:443/pair/#c=${CODE.uppercase()}") shouldBe
                PairingLink(CODE, "https://media.example.com")
        }

        test("anything else is refused") {
            val app = "anystream://pair?c=$CODE&s=https%3A%2F%2Fmedia.example.com"
            listOf(
                "",
                CODE,
                "anystream://pair",
                "anystream://pair?c=$CODE",
                "anystream://pair?s=https%3A%2F%2Fmedia.example.com",
                "anystream://pair?c=password&s=https%3A%2F%2Fmedia.example.com",
                "anystream://open/pair?c=$CODE&s=https%3A%2F%2Fmedia.example.com",
                "$app&c=$CODE",
                "$app&s=https%3A%2F%2Fother.example",
                "$app&password=a",
                "$app\n",
                "$app%zz",
                "$app%40evil.example",
                "$app%0Aother.example",
                "$app${"a".repeat(600)}",
                "https://media.example.com/pair?c=$CODE",
                "https://media.example.com/other#c=$CODE",
                "https://media.example.com/pair/x#c=$CODE",
                "https://home.example@evil.example/pair#c=$CODE",
                "ftp://media.example.com/pair#c=$CODE",
                "javascript://media.example.com/pair#c=$CODE",
                // Looks like an a.
                "https://h\u0430me.example/pair#c=$CODE",
            ).forEach { withClue(it) { PairingLink.parse(it) shouldBe null } }
            PairingLink.findCode("a password") shouldBe null
            PairingLink.findCode(CODE.uppercase()) shouldBe CODE
        }

        test("only the code is shown when a phone can't open the server") {
            listOf(
                null,
                "",
                "http://localhost:8888",
                "http://media.localhost",
                "http://127.0.0.1:8888",
                "http://[::1]:8888",
                "https://media.example.com/anystream",
            ).forEach { withClue(it) { PairingLink.textFor(CODE, it) shouldBe CODE } }
            PairingLink.textFor(CODE, "https://localhost.example/") shouldBe "https://localhost.example/pair#c=$CODE"
        }
    })
