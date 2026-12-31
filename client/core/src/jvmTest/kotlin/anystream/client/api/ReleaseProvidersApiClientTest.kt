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
package anystream.client.api

import anystream.client.AnyStreamClientException
import anystream.client.json
import anystream.models.ReleaseProviderId
import anystream.models.api.NewReleaseProviderBody
import anystream.models.api.ReleaseProviderSettings
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.plugins.HttpTimeoutCapability
import io.ktor.http.HttpStatusCode

private const val SITE = """{"id":"bay","name":"Bay","protocol":"TORRENT","settings":{},"siteId":"bay","savedFields":["COOKIES"]}"""

class ReleaseProvidersApiClientTest :
    FunSpec({
        val body = NewReleaseProviderBody("bay", ReleaseProviderSettings(isEnabled = true), mapOf("COOKIES" to "uid=s3cret"))

        test("a site is found, tested, added and removed") {
            val requests = mutableListOf<String>()
            val bodies = mutableListOf<String>()
            val (core, engine) = fakeCore { request ->
                requests += "${request.method.value} ${request.url.encodedPath}"
                bodies += request.body.toByteArray().decodeToString()
                when (request.url.encodedPath.substringAfterLast('/')) {
                    "catalog" -> respondJson("""{"sites":[{"id":"bay","name":"Bay","routes":[],"new":1}]}""")
                    "check" -> respondJson("""{"isWorking":true}""")
                    "bay" -> respondJson("", HttpStatusCode.NoContent)
                    else -> respondJson(SITE, HttpStatusCode.Created)
                }
            }
            val client = ReleaseProvidersApiClient(core)
            client.getCatalog()?.sites?.map { it.name } shouldBe listOf("Bay")
            client.check(body).isWorking shouldBe true
            client.add(body).savedFields shouldBe listOf("COOKIES")
            client.remove(ReleaseProviderId("bay"))
            requests shouldBe listOf(
                "GET /api/release-providers/catalog",
                "POST /api/release-providers/check",
                "POST /api/release-providers",
                "DELETE /api/release-providers/bay",
            )
            val sent = json.decodeFromString<NewReleaseProviderBody>(bodies[2])
            sent.credentials shouldBe body.credentials
            sent.settings shouldBe body.settings
            "$body" shouldNotContain "s3cret"
            engine.close()
        }

        test("an older server has no catalog, which isn't a failure") {
            listOf(HttpStatusCode.NotFound, HttpStatusCode.MethodNotAllowed).forEach { status ->
                val (core, engine) = fakeCore { respondJson("", status) }
                ReleaseProvidersApiClient(core).getCatalog().shouldBeNull()
                engine.close()
            }
            val (core, engine) = fakeCore { respondJson("", HttpStatusCode.InternalServerError) }
            shouldThrow<AnyStreamClientException> { ReleaseProvidersApiClient(core).getCatalog() }
            engine.close()
        }

        test("the removal waits longer than anything else, as the server does") {
            var timeout: Long? = null
            val (core, engine) = fakeCore { request ->
                timeout = request.getCapabilityOrNull(HttpTimeoutCapability)?.socketTimeoutMillis
                respondJson("", HttpStatusCode.NoContent)
            }
            ReleaseProvidersApiClient(core).remove(ReleaseProviderId("bay"))
            timeout shouldBe 100_000
            engine.close()
        }

        test("nobody thinks that a site was removed when it wasn't") {
            val (core, engine) = fakeCore { respondJson("", HttpStatusCode.NotFound) }
            shouldThrow<AnyStreamClientException> { ReleaseProvidersApiClient(core).remove(ReleaseProviderId("bay")) }
                .response
                ?.status shouldBe HttpStatusCode.NotFound
            engine.close()
        }

        test("a site of an older server has nothing of the new") {
            val (core, engine) = fakeCore { respondJson("""{"providers":[{"id":"a","name":"A","protocol":null,"settings":{}}]}""") }
            val site = ReleaseProvidersApiClient(core).getAll().single()
            site.route.shouldBeNull()
            site.siteId.shouldBeNull()
            site.savedFields.shouldBeEmpty()
            site.isGone shouldBe false
            engine.close()
        }
    })
