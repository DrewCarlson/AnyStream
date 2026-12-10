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

import anystream.config.getPath
import anystream.models.api.PluginBody
import anystream.models.api.PluginInfo
import anystream.models.api.PluginsResponse
import anystream.models.api.ServerTask
import anystream.service.plugins.TEST_PLUGIN
import anystream.service.plugins.writePlugin
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType

private const val PLUGINS = "/api/admin/plugins"

class PluginsIntegrationTest :
    FunSpec({
        test("administrators find, enable and change plugins of the folder") {
            integrationTest {
                val admin = signupAdmin()
                val response = client.get(PLUGINS) { withSession(admin) }.body<PluginsResponse>()
                response.plugins.shouldBeEmpty()
                getPath(response.folder).resolve("test.jar").writePlugin()

                suspend fun update(
                    id: String,
                    body: PluginBody,
                ) = client.put("$PLUGINS/$id") {
                    withSession(admin)
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }

                val found = client.post("$PLUGINS/reload") { withSession(admin) }.body<PluginsResponse>().plugins
                found.single().isRunning shouldBe false
                update(TEST_PLUGIN, PluginBody(true, mapOf("token" to "s3cret"))).body<PluginInfo>().isRunning shouldBe true
                client.get(PLUGINS) { withSession(admin) }.bodyAsText() shouldNotContain "s3cret"

                val task = "plugin.$TEST_PLUGIN.work"
                client
                    .get("/api/admin/tasks") { withSession(admin) }
                    .body<List<ServerTask>>()
                    .map { it.id } shouldContain task
                client.post("/api/admin/tasks/$task/start") { withSession(admin) }.status.value / 100 shouldBe 2

                update(TEST_PLUGIN, PluginBody(true, mapOf("count" to "many"))).status shouldBe HttpStatusCode.UnprocessableEntity
                update("org.example.unknown", PluginBody(true)).status shouldBe HttpStatusCode.NotFound
                update(TEST_PLUGIN, PluginBody(false)).body<PluginInfo>().isRunning shouldBe false
            }
        }
    })
