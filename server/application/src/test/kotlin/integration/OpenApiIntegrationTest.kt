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
import anystream.models.api.API_KEY_HEADER
import anystream.service.openapi.Operations
import anystream.service.openapi.findApiRoutes
import anystream.service.openapi.isRuleFor
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Some routes only exist with an identity provider. */
private val WITH_PROVIDER = AnyStreamConfig.Oidc(
    enable = true,
    provider = AnyStreamConfig.Oidc.Provider(
        name = "idp",
        endpoint = "https://idp.test",
        clientId = "client",
        clientSecret = "secret",
    ),
)

private val WITH_DOWNLOADS = AnyStreamConfig.QbittorrentCredentials("http://qbittorrent.test", "user", "password")

class OpenApiIntegrationTest :
    FunSpec({
        test("every route is described, or internal for a reason") {
            integrationTest(oidc = WITH_PROVIDER, qbittorrent = WITH_DOWNLOADS) {
                val operations = Operations.load()
                val described = operations.groups.values.flatMap { it.keys }
                val routes = findApiRoutes(server.routing {})

                withClue("Describe these routes in src/main/resources/openapi/operations.json, or add them to its internal ones") {
                    routes.filterNot { it.key in described || operations.isInternal(it) }.map { it.key }.shouldBeEmpty()
                }
                withClue("These routes don't exist anymore") {
                    (described - routes.map { it.key }.toSet()).shouldBeEmpty()
                    operations.internal.keys
                        .filterNot { rule -> routes.any(rule::isRuleFor) }
                        .shouldBeEmpty()
                }
                withClue("These routes are described twice") {
                    described
                        .groupingBy { it }
                        .eachCount()
                        .filterValues { it > 1 }
                        .keys
                        .shouldBeEmpty()
                }
            }
        }

        test("the description is complete and tells who can use a route") {
            integrationTest {
                val response = client.get("/api/openapi.json")
                response.status shouldBe HttpStatusCode.OK
                val api = Json.parseToJsonElement(response.bodyAsText()).jsonObject
                api.text("openapi") shouldBe "3.1.0"
                val schemas = api.at("components").at("schemas")
                val schemes = api.at("components").at("securitySchemes")
                schemas.keys.shouldContainAll(api.references().map { it.removePrefix("#/components/schemas/") })
                schemes.at("apiKey").text("name") shouldBe API_KEY_HEADER

                fun operation(
                    path: String,
                    method: String,
                ) = api.at("paths").at(path).at(method)

                fun JsonObject.logins() = getValue("security").jsonArray.flatMap { it.jsonObject.keys }

                fun JsonObject.parameters() = getValue("parameters").jsonArray.map { it.jsonObject.text("name") }

                operation("/api/health", "get").logins().shouldBeEmpty()
                operation("/api/api-keys", "get").logins() shouldBe listOf("device")
                operation("/api/home", "get").logins() shouldBe listOf("bearerKey", "apiKey", "device")
                val stats = operation("/api/admin/stats", "get").text("description").orEmpty()
                stats shouldContain "ConfigureSystem"
                stats.contains("read-only") shouldBe false
                operation("/api/library/{libraryId}/scan", "get").text("description").orEmpty() shouldContain "read-only"
                operation("/api/watchlist/{metadataId}", "put").text("description").orEmpty() shouldContain "read-only"
                operation("/api/library/{libraryId}", "get").parameters() shouldContainAll listOf("libraryId", "offset", "genre")
                operation("/api/image/{imageKey}/{imageType}.jpg", "get").parameters() shouldContain "imageType"

                val user = schemas.at("UserPublic")
                user.at("properties").at("id").text("type") shouldBe "string"
                user.getValue("required").jsonArray.map { it.jsonPrimitive.content } shouldContain "id"
                val key = schemas.at("ApiKeyInfo")
                key.at("properties").at("createdAt").text("format") shouldBe "date-time"
                key
                    .at("properties")
                    .at("expiresAt")
                    .getValue("type")
                    .jsonArray
                    .map { it.jsonPrimitive.content } shouldBe
                    listOf("string", "null")
                key.getValue("required").jsonArray.map { it.jsonPrimitive.content } shouldNotContain "expiresAt"
            }
        }
    })

private fun JsonObject.at(name: String): JsonObject = getValue(name).jsonObject

private fun JsonObject.text(name: String): String? = get(name)?.jsonPrimitive?.contentOrNull

private fun JsonElement.references(): Set<String> =
    when (this) {
        is JsonObject -> values.flatMapTo(mutableSetOf()) { it.references() } + setOfNotNull((get("\$ref") as? JsonPrimitive)?.content)
        is JsonArray -> flatMapTo(mutableSetOf()) { it.references() }
        is JsonPrimitive -> emptySet()
    }
