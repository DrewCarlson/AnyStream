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

import io.ktor.server.auth.AuthenticationRouteSelector
import io.ktor.server.routing.HttpMethodRouteSelector
import io.ktor.server.routing.PathSegmentConstantRouteSelector
import io.ktor.server.routing.PathSegmentOptionalParameterRouteSelector
import io.ktor.server.routing.PathSegmentParameterRouteSelector
import io.ktor.server.routing.PathSegmentTailcardRouteSelector
import io.ktor.server.routing.PathSegmentWildcardRouteSelector
import io.ktor.server.routing.RouteSelector
import io.ktor.server.routing.RoutingNode
import io.ktor.server.routing.getAllRoutes
import org.drewcarlson.ktor.permissions.AuthorizedRouteSelector

private val PARAMETER = Regex("""\{(\w+)\}""")

/** A route of the server, with what Ktor knows about it. */
internal class ApiRoute(
    node: RoutingNode,
) {
    /** The nearest comes first. */
    private val selectors: List<RouteSelector> = generateSequence(node) { it.parent }.map { it.selector }.toList()

    val method: String = selectors.firstNotNullOfOrNull { (it as? HttpMethodRouteSelector)?.method?.value } ?: "ANY"

    val path: String = selectors.asReversed().mapNotNull(::segmentOf).joinToString("/", prefix = "/")

    /** How it is named in `operations.json`. */
    val key: String = "$method $path"

    val pathParameters: List<String> = PARAMETER.findAll(path).map { it.groupValues[1] }.toList()

    /** The names given to `authenticate`, empty when nobody has to sign in. */
    val logins: List<String?> = selectors.filterIsInstance<AuthenticationRouteSelector>().flatMap { it.names }

    /** Contains the names of the permissions, null when none is needed. */
    val permission: String? = selectors.firstOrNull { it is AuthorizedRouteSelector }?.toString()
}

/** All routes of the server that [node] belongs to. */
internal fun findApiRoutes(node: RoutingNode): List<ApiRoute> =
    generateSequence(node) { it.parent }
        .last()
        .getAllRoutes()
        .map(::ApiRoute)
        .distinctBy { it.key }

private fun segmentOf(selector: RouteSelector): String? =
    when (selector) {
        is PathSegmentConstantRouteSelector -> selector.value
        is PathSegmentParameterRouteSelector -> "${selector.prefix.orEmpty()}{${selector.name}}${selector.suffix.orEmpty()}"
        is PathSegmentOptionalParameterRouteSelector -> "${selector.prefix.orEmpty()}{${selector.name}}${selector.suffix.orEmpty()}"
        is PathSegmentTailcardRouteSelector -> "${selector.prefix}{${selector.name.ifEmpty { "path" }}}"
        is PathSegmentWildcardRouteSelector -> "*"
        else -> null
    }
