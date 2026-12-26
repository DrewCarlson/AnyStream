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
package anystream.routes

import anystream.commands.WorkerOutcome
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode.Companion.BadGateway
import io.ktor.http.HttpStatusCode.Companion.ServiceUnavailable
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.RoutingContext

/** Tells when a metadata provider can be asked again, if it only isn't ready yet. */
internal suspend fun RoutingContext.respondProviderFailure(failure: WorkerOutcome.Failure) {
    if (failure !is WorkerOutcome.Failure.NotReady) return call.respond(BadGateway)
    val seconds = (failure.retryAt - System.currentTimeMillis()) / 1000 + 1
    call.response.header(HttpHeaders.RetryAfter, seconds.coerceAtLeast(1))
    call.respond(ServiceUnavailable)
}
