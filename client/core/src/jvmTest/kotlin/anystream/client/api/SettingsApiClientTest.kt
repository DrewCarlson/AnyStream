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

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import io.ktor.http.fullPath

private const val SETTING_JSON = """
    {
      "key": "workers.discover",
      "value": "4",
      "type": "int",
      "tier": "advanced",
      "category": "workers",
      "title": "Discover pool size",
      "description": "Number of discover workers",
      "defaultValue": "2",
      "constraints": null,
      "updatedAt": 0
    }
"""

class SettingsApiClientTest :
    FunSpec({
        test("list sends GET /api/settings without tier") {
            val (core, engine) = fakeCore { _ -> respondJson("[]") }
            val client = SettingsApiClient(core)

            client.list()

            engine.requestHistory[0].url.fullPath shouldBe "/api/settings"
        }

        test("list with tier passes the query parameter") {
            val (core, engine) = fakeCore { _ -> respondJson("[]") }
            val client = SettingsApiClient(core)

            client.list(tier = "basic")

            engine.requestHistory[0].url.fullPath shouldBe "/api/settings?tier=basic"
        }

        test("get sends GET /api/settings/{key}") {
            val (core, engine) = fakeCore { _ -> respondJson(SETTING_JSON) }
            val client = SettingsApiClient(core)

            val view = client.get("workers.discover")

            view.key shouldBe "workers.discover"
            engine.requestHistory[0].url.fullPath shouldBe "/api/settings/workers.discover"
        }

        test("update sends PUT with body") {
            val (core, engine) = fakeCore { _ -> respondJson(SETTING_JSON) }
            val client = SettingsApiClient(core)

            client.update("workers.discover", "4")

            val request: HttpRequestData = engine.requestHistory[0]
            request.method shouldBe HttpMethod.Put
            request.url.fullPath shouldBe "/api/settings/workers.discover"
            val body = (request.body as TextContent).text
            body shouldBe """{"value":"4"}"""
        }

        test("reset sends POST /api/settings/{key}/reset") {
            val (core, engine) = fakeCore { _ -> respondJson(SETTING_JSON) }
            val client = SettingsApiClient(core)

            client.reset("workers.discover")

            engine.requestHistory[0].method shouldBe HttpMethod.Post
            engine.requestHistory[0].url.fullPath shouldBe "/api/settings/workers.discover/reset"
        }
    })
