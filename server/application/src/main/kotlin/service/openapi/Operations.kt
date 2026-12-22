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

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private const val FILE = "/openapi/operations.json"
private const val EVERYTHING_BELOW = "/**"

/**
 * What only people can tell about the routes. Everything else is read from the routes and models themselves. The file is
 * also the source of `docs/10-api-reference.md`.
 */
@Serializable
internal class Operations(
    /** Routes that aren't described, with the reason. Two stars at the end stand for all routes below a path. */
    val internal: Map<String, String>,
    /** The routes of each topic, like `GET /api/home`. */
    val groups: Map<String, Map<String, Operation>>,
) {
    fun isInternal(route: ApiRoute): Boolean = internal.keys.any { it.isRuleFor(route) }

    companion object {
        fun load(): Operations {
            val file = checkNotNull(Operations::class.java.getResource(FILE)) { "$FILE is missing" }
            return Json.decodeFromString(file.readText())
        }
    }
}

/** Whether an entry of [Operations.internal] is for the [route]. */
internal fun String.isRuleFor(route: ApiRoute): Boolean =
    this == route.key || (endsWith(EVERYTHING_BELOW) && route.path.startsWith(removeSuffix("**")))

@Serializable
internal class Operation(
    val summary: String,
    /** The type of each query parameter and what it does, like `integer: How many to skip`. */
    val query: Map<String, String> = emptyMap(),
    /** A model whose fields are query parameters too. */
    val queryModel: String? = null,
    /** Either the type of a file or a model, see [ApiSchemas.typeOf]. */
    val body: String? = null,
    /** Like [body], null when only the status matters. */
    val response: String? = null,
)
