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
package anystream.util

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.hooks.CallFailed
import io.ktor.server.engine.defaultExceptionStatusCode
import io.ktor.server.response.respondText
import kotlinx.coroutines.CancellationException

internal const val SERVER_ERROR = "Something went wrong on the server."

/**
 * Answers unexpected errors without their message, which can have parts of the database or paths. The engine still writes them to the
 * log, and answers those that are about the request.
 */
internal val NeutralErrors = createApplicationPlugin("NeutralErrors") {
    on(CallFailed) { call, cause ->
        val isUnexpected = cause !is CancellationException && defaultExceptionStatusCode(cause) == null
        if (isUnexpected && !call.response.isCommitted) call.respondText(SERVER_ERROR, status = HttpStatusCode.InternalServerError)
    }
}
