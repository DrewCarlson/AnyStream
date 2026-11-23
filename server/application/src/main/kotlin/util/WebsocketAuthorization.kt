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

import anystream.data.UserSession
import io.ktor.server.application.*
import io.ktor.server.websocket.*
import io.ktor.util.*
import io.ktor.websocket.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private val TOKEN_TIMEOUT = 30.seconds

/** A little longer than the time in which the session storage ignores the next call. */
private val SEEN_INTERVAL = 6.minutes

class WebsocketAuthorization {
    private lateinit var extractUserSession: suspend (token: String) -> UserSession?
    private var awaitSessionEnd: suspend (token: String) -> Unit = { awaitCancellation() }
    private var markSeen: (token: String) -> Unit = {}

    suspend fun userSessionFor(token: String): UserSession? {
        return extractUserSession(token)
    }

    suspend fun awaitEnd(token: String) = awaitSessionEnd(token)

    /** A player only uses its socket for hours. Runs until it is cancelled. */
    suspend fun keepSeen(token: String) {
        while (true) {
            markSeen(token)
            delay(SEEN_INTERVAL)
        }
    }

    fun extractUserSession(body: suspend (token: String) -> UserSession?) {
        this.extractUserSession = body
    }

    fun awaitSessionEnd(body: suspend (token: String) -> Unit) {
        this.awaitSessionEnd = body
    }

    fun markSeen(body: (token: String) -> Unit) {
        this.markSeen = body
    }

    companion object Plugin :
        BaseApplicationPlugin<ApplicationCallPipeline, WebsocketAuthorization, WebsocketAuthorization> {
        override val key = AttributeKey<WebsocketAuthorization>("WebsocketAuthorization")

        override fun install(
            pipeline: ApplicationCallPipeline,
            configure: WebsocketAuthorization.() -> Unit,
        ): WebsocketAuthorization {
            return WebsocketAuthorization().also(configure)
        }
    }
}

/**
 * Runs [block] for the user of the token in the first message. It is cancelled when their session ends,
 * so it also stops for clients that ignore the closed connection.
 */
suspend fun DefaultWebSocketServerSession.withUserSession(block: suspend (UserSession) -> Unit) {
    val authorization = application.plugin(WebsocketAuthorization)
    val token = withTimeoutOrNull(TOKEN_TIMEOUT) { incoming.receiveCatching().getOrNull() as? Frame.Text }?.readText()
    val session = token?.let { authorization.userSessionFor(it) }
        ?: return close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Authentication required"))
    val hasEnded = coroutineScope {
        launch { authorization.keepSeen(token) }
        val end = async { authorization.awaitEnd(token) }
        val work = async { block(session) }
        select {
            end.onAwait { true }
            work.onAwait { false }
        }.also { coroutineContext.cancelChildren() }
    }
    if (hasEnded) close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "You were signed out"))
}
