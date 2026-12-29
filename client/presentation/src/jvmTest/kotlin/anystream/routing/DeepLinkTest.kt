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
package anystream.routing

import anystream.models.MetadataId
import anystream.models.api.PairingLink
import anystream.models.api.WatchGroupId
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class DeepLinkTest :
    FunSpec({
        val id = MetadataId("65f0c1a2b3c4d5e6f7a8b9c0")

        test("links lead to a title of any server") {
            parseDeepLink("anystream://open/media/$id") shouldBe DeepLink(id)
            parseDeepLink("anystream://open/media/$id/?utm=1") shouldBe DeepLink(id)
            parseDeepLink("anystream://open/play/$id") shouldBe DeepLink(id, isPlaying = true)
            mapOf(
                "http%3A%2F%2F192.168.1.5%3A8888" to "http://192.168.1.5:8888",
                "https://Media.Example.com:443/" to "https://media.example.com",
                "http://[fd00::1]:8888" to "http://[fd00::1]:8888",
            ).forEach { (server, expected) ->
                parseDeepLink("anystream://open/media/$id?server=$server") shouldBe DeepLink(id, expected)
            }
        }

        test("links can invite to a group, anything else is no group") {
            parseDeepLink("anystream://open/media/$id?group=0a1b2c3d4e") shouldBe DeepLink(id, groupId = WatchGroupId("0a1b2c3d4e"))
            listOf("", "a", "0a1b2c3d4e/..", "a".repeat(65)).forEach {
                parseDeepLink("anystream://open/media/$id?group=$it") shouldBe DeepLink(id)
            }
        }

        test("links can be read again") {
            val invitation = DeepLink(id, "https://media.example.com", groupId = WatchGroupId("0a1b2c3d4e"))
            listOf(DeepLink(id), invitation, DeepLink(id, "https://media.example.com:8443", isPlaying = true)).forEach {
                parseDeepLink(it.toUrl()) shouldBe it
            }
        }

        test("anything else is refused") {
            val media = "anystream://open/media/$id"
            listOf(
                "",
                "anystream:",
                "anystream://open",
                "anystream://open/media",
                "anystream://open/media/",
                "anystream://open/delete/$id",
                "anystream://auth/callback?code=a&isNewUser=false",
                "https://open/media/$id",
                "intent://open/media/$id",
                "$media/watched",
                "$media#fragment",
                "$media\n",
                "anystream://open/media/../../users",
                "anystream://open/media/%2e%2e%2fusers",
                "anystream://open/media/a b",
                "anystream://user@open/media/$id",
                "anystream://open/media/${"a".repeat(65)}",
                "$media?server=",
                "$media?server=media.example.com",
                "$media?server=ftp://media.example.com",
                "$media?server=javascript:alert(1)",
                "$media?server=https://home.example%40evil.example",
                "$media?server=https://evil.example/home.example",
                "$media?server=https://evil.example%3Fa",
                "$media?server=https://evil.example%0Ahome.example",
                // Looks like an a.
                "$media?server=https://h%D0%B0me.example",
                "$media?server=https://a.example&server=https://b.example",
                "$media?server=%zz",
            ).forEach { withClue(it) { parseDeepLink(it) shouldBe null } }
        }

        test("only links that the user has chosen play something, and the last one counts") {
            val links = DeepLinks()
            links.open("anystream://open/play/first") shouldBe true
            links.pending.value shouldBe DeepLink(MetadataId("first"))
            links.open("anystream://open/play/second", canPlay = true) shouldBe true
            links.open("anystream://open/other/third") shouldBe false
            val second = DeepLink(MetadataId("second"), isPlaying = true)
            links.pending.value shouldBe second
            links.finish(DeepLink(MetadataId("first")))
            links.pending.value shouldBe second
            links.finish(second)
            links.pending.value shouldBe null
        }

        test("the code of another device is no link to a title, and ends after a while") {
            val time = TestTimeSource()
            val links = DeepLinks(time)
            val code = PairingLink("0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0", "https://media.example.com")
            listOf(code.toAppUrl(), code.toWebUrl(), "anystream-pair:1:a:b:4000:192.168.0.7").forEach { url ->
                withClue(url) {
                    links.open(url) shouldBe true
                    links.pairing.value?.text shouldBe url
                }
            }
            links.pending.value shouldBe null
            val opened = checkNotNull(links.pairing.value)
            time += 2.minutes
            opened.isOld shouldBe false
            time += 1.seconds
            opened.isOld shouldBe true

            links.open("anystream://open/media/$id") shouldBe true
            links.open("anystream://pair?c=other") shouldBe false
            links.pairing.value shouldBe opened
            links.clear()
            links.pairing.value shouldBe null
        }
    })
