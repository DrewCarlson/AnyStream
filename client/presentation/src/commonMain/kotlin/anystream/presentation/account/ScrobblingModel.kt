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
package anystream.presentation.account

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClientException
import anystream.client.api.ScrobblingApiClient
import anystream.models.api.ScrobbleConnection
import anystream.models.api.ScrobbleLogin
import anystream.models.api.ScrobbleLoginState
import anystream.models.api.ScrobbleService
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.seconds

/** Services that get what the user watches or listens to. */
data class ScrobblingModel(
    /** Empty until they are loaded, and with older servers. */
    val connections: List<ScrobbleConnection> = emptyList(),
    /** The service that the user connects at the moment. */
    val connecting: ScrobbleService? = null,
    /** Null until it is there, and for services with [ScrobbleService.needsToken]. */
    val login: ScrobbleLogin? = null,
    val isBusy: Boolean = false,
    /** Why the last change has failed. */
    val error: String? = null,
    val onConnect: (ScrobbleService) -> Unit = {},
    /** For [connecting]. */
    val onEnterToken: (String) -> Unit = {},
    val onCancel: () -> Unit = {},
    val onDisconnect: (ScrobbleService) -> Unit = {},
)

/** Like "Movies and episodes", or "Connected as Lea · 2 waiting to sync". */
val ScrobbleConnection.details: String
    get() {
        val name = accountName ?: return if (service.isForMusic) "Music" else "Movies and episodes"
        return listOfNotNull("Connected as $name", "$waiting waiting to sync".takeIf { waiting > 0 }).joinToString(" · ")
    }

/** What the user should know about a connection that doesn't work. */
val ScrobbleConnection.warning: String?
    get() = problem?.let { if (isRejected) "$it Reconnect to continue. Nothing will be lost." else "$it The server will try again later." }

/** @param loads another number loads the connections again. */
@Composable
internal fun scrobblingModel(
    client: ScrobblingApiClient,
    loads: Int,
): ScrobblingModel {
    val scope = rememberCoroutineScope()
    var connections by remember { mutableStateOf(emptyList<ScrobbleConnection>()) }
    var connecting by remember { mutableStateOf<ScrobbleService?>(null) }
    var login by remember { mutableStateOf<ScrobbleLogin?>(null) }
    var isBusy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    suspend fun load() {
        try {
            connections = client.getConnections()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Older servers have none.
        }
    }

    fun close() {
        connecting = null
        login = null
    }

    fun change(
        failure: String,
        request: suspend () -> Unit,
    ) {
        if (isBusy) return
        isBusy = true
        error = null
        scope.launch {
            try {
                request()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // The server tells what is wrong with the token or the service, or that somebody has to sign in for it.
                val isExplained =
                    (e as? AnyStreamClientException)?.response?.status in setOf(HttpStatusCode.BadRequest, HttpStatusCode.Forbidden)
                error = if (isExplained) e.message else failure
            } finally {
                isBusy = false
            }
        }
    }

    LaunchedEffect(loads) { load() }

    val current = login
    val service = connecting
    LaunchedEffect(current) {
        if (current == null || service == null) return@LaunchedEffect
        while (true) {
            delay(current.intervalSeconds.coerceAtLeast(1).seconds)
            val state = try {
                client.checkLogin(service, current.id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // The connection can be lost while the user is on the other page.
                continue
            }
            when (state) {
                ScrobbleLoginState.WAITING -> continue
                ScrobbleLoginState.CONNECTED -> load()
                ScrobbleLoginState.ENDED -> error = "Couldn't connect ${service.label}. Try again."
            }
            close()
            break
        }
    }

    return ScrobblingModel(
        connections = connections,
        connecting = connecting,
        login = login,
        isBusy = isBusy,
        error = error,
        onConnect = { chosen ->
            if (!isBusy) {
                close()
                connecting = chosen
                error = null
                if (!chosen.needsToken) {
                    change("Couldn't connect ${chosen.label}. Try again.") {
                        try {
                            val started = client.startLogin(chosen)
                            if (connecting == chosen) login = started
                        } catch (e: Throwable) {
                            close()
                            throw e
                        }
                    }
                }
            }
        },
        onEnterToken = { token ->
            connecting?.let { chosen ->
                change("Couldn't connect ${chosen.label}. Try again.") {
                    withContext(NonCancellable) { client.connect(chosen, token) }
                    close()
                    load()
                }
            }
        },
        onCancel = {
            close()
            error = null
        },
        onDisconnect = { chosen ->
            change("Couldn't disconnect ${chosen.label}. Try again.") {
                // Leaving the screen must not keep what the user has ended.
                withContext(NonCancellable) { client.disconnect(chosen) }
                close()
                load()
            }
        },
    )
}
