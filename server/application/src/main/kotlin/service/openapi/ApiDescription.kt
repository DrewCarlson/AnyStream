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
package anystream.service.openapi

import anystream.data.UserSession
import anystream.models.Permission
import anystream.models.api.API_KEY_HEADER
import anystream.util.CHANGES
import anystream.util.DEVICE_ONLY
import io.ktor.http.HttpMethod
import kotlinx.serialization.json.JsonArrayBuilder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

private const val ABOUT =
    "The API of AnyStream, which its own apps use too. It can change with a new version of the server. " +
        "The server always sends all fields of an answer. Fields of a request that aren't required can be left out."
private const val API_KEY = "apiKey"
private const val BEARER_KEY = "bearerKey"
private const val DEVICE = "device"
private val EVERY_LOGIN = listOf(BEARER_KEY, API_KEY, DEVICE)
private val READING = setOf(HttpMethod.Get.value, HttpMethod.Head.value)

/** The OpenAPI description of the [routes] that are in [operations]. */
internal fun describeApi(
    routes: List<ApiRoute>,
    operations: Operations,
): JsonObject {
    val schemas = ApiSchemas()
    val routesByKey = routes.associateBy { it.key }
    val described = operations.groups.flatMap { (group, entries) ->
        entries.mapNotNull { (key, operation) -> routesByKey[key]?.let { it to describe(it, group, operation, schemas) } }
    }
    return buildJsonObject {
        put("openapi", "3.1.0")
        putJsonObject("info") {
            put("title", "AnyStream")
            put("version", "1")
            put("description", ABOUT)
        }
        putJsonArray("tags") { operations.groups.keys.forEach { group -> addJsonObject { put("name", group) } } }
        putJsonObject("paths") {
            described.groupBy { (route) -> route.path }.forEach { (path, entries) ->
                put(path, JsonObject(entries.associate { (route, operation) -> route.method.lowercase() to operation }))
            }
        }
        putJsonObject("components") {
            putJsonObject("securitySchemes") { logins() }
            put("schemas", schemas.components)
        }
    }
}

private fun describe(
    route: ApiRoute,
    group: String,
    operation: Operation,
    schemas: ApiSchemas,
): JsonObject =
    buildJsonObject {
        put(
            "operationId",
            route.key
                .lowercase()
                .replace(Regex("[^a-z0-9]+"), "_")
                .trim('_'),
        )
        put("summary", operation.summary)
        accessOf(route)?.let { put("description", it) }
        putJsonArray("tags") { add(group) }
        putJsonArray("security") {
            val logins = when {
                route.logins.isEmpty() -> emptyList()
                DEVICE_ONLY in route.logins -> listOf(DEVICE)
                else -> EVERY_LOGIN
            }
            logins.forEach { login -> addJsonObject { putJsonArray(login) {} } }
        }
        putJsonArray("parameters") { parameters(route, operation, schemas) }
        operation.body?.let { type ->
            putJsonObject("requestBody") {
                put("required", true)
                content(type, schemas)
            }
        }
        putJsonObject("responses") { responses(route, operation, schemas) }
    }

/** Who can use it, null when the login says it all. */
private fun accessOf(route: ApiRoute): String? {
    val permissions = Permission.all.filter { it.toString() in route.permission.orEmpty() }
    return listOfNotNull(
        permissions.takeIf { it.isNotEmpty() }?.joinToString(" or ", prefix = "Needs the permission ", postfix = "."),
        "API keys can't be used.".takeIf { DEVICE_ONLY in route.logins },
        "Not with an API key that can only read.".takeIf {
            CHANGES in route.logins || (route.logins.isNotEmpty() && DEVICE_ONLY !in route.logins && route.method !in READING)
        },
    ).joinToString(" ").ifEmpty { null }
}

private fun JsonArrayBuilder.parameters(
    route: ApiRoute,
    operation: Operation,
    schemas: ApiSchemas,
) {
    route.pathParameters.forEach { name ->
        addJsonObject {
            put("name", name)
            put("in", "path")
            put("required", true)
            putJsonObject("schema") { put("type", "string") }
        }
    }
    operation.query.forEach { (name, description) ->
        addJsonObject {
            put("name", name)
            put("in", "query")
            put("description", description.substringAfter(": "))
            putJsonObject("schema") { put("type", description.substringBefore(": ")) }
        }
    }
    operation.queryModel?.let(schemas::fieldsOf)?.filterKeys { it !in operation.query }?.forEach { (name, schema) ->
        addJsonObject {
            put("name", name)
            put("in", "query")
            put("schema", schema)
        }
    }
}

private fun JsonObjectBuilder.responses(
    route: ApiRoute,
    operation: Operation,
    schemas: ApiSchemas,
) {
    putJsonObject("2XX") {
        put("description", if (operation.response == null) "Done, without content" else "The answer")
        operation.response?.let { content(it, schemas) }
    }
    val failures = buildMap<String, String> {
        if (route.logins.isNotEmpty()) {
            put("401", "Nobody is signed in, or the key is not valid")
            put("403", "The user or the key isn't allowed to do this")
        }
        if (route.pathParameters.isNotEmpty()) put("404", "It doesn't exist, or the user can't see it")
        if (operation.body != null || operation.query.isNotEmpty()) put("422", "Something in the request is missing or not valid")
    }
    failures.forEach { (status, description) -> putJsonObject(status) { put("description", description) } }
}

private fun JsonObjectBuilder.content(
    type: String,
    schemas: ApiSchemas,
) {
    val isFile = '/' in type
    putJsonObject("content") {
        putJsonObject(if (isFile) type else "application/json") {
            if (!isFile) put("schema", schemas.typeOf(type))
        }
    }
}

private fun JsonObjectBuilder.logins() {
    putJsonObject(BEARER_KEY) {
        put("type", "http")
        put("scheme", "bearer")
        put("description", "An API key from Settings > Account")
    }
    putJsonObject(API_KEY) {
        put("type", "apiKey")
        put("in", "header")
        put("name", API_KEY_HEADER)
        put("description", "The same key, if something in front of the server uses the bearer token itself")
    }
    putJsonObject(DEVICE) {
        put("type", "apiKey")
        put("in", "header")
        put("name", UserSession.KEY)
        put("description", "The token of a signed in device, from the same header of the answer to POST /api/users/session")
    }
}
