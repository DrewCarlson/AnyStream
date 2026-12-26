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
package anystream.client.pairing

import anystream.models.ServerAnnouncement
import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.InetSocketAddress
import io.ktor.network.sockets.ServerSocket
import io.ktor.network.sockets.Socket
import io.ktor.network.sockets.aSocket
import io.ktor.network.sockets.openReadChannel
import io.ktor.network.sockets.openWriteChannel
import io.ktor.utils.io.readLineStrict
import io.ktor.utils.io.writeStringUtf8
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.time.Duration.Companion.seconds

private const val MAX_LINE = 2048L
private const val MAX_CONNECTIONS = 8

private val RETRY_INTERVAL = 5.seconds
private val CONNECT_TIMEOUT = 2.seconds
private val REQUEST_TIMEOUT = 5.seconds

/** Longer than a device tries to reach a server. */
private val ANSWER_TIMEOUT = 30.seconds

private val json = Json { ignoreUnknownKeys = true }

@Serializable
private class ServerRequest(
    val serverUrl: String,
    /** Another one for every request, so that the answer to an earlier one can't be repeated. */
    val nonce: String,
)

/** What a code stands for. Replaced after each server, so that a picture of the code can't be used again. */
private class Credentials(
    val key: PairingKey,
) {
    val secret: String = createSecret()
}

/** Sends one line in each direction with TCP. */
internal class SocketNearbyPairing(
    private val findAddresses: () -> List<String>,
) : NearbyPairing {
    override fun codes(onServer: suspend (serverUrl: String) -> NearbyPairingAnswer): Flow<String?> =
        channelFlow {
            while (true) {
                try {
                    listen(onServer) { send(it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    send(null)
                    delay(RETRY_INTERVAL)
                }
            }
        }.distinctUntilChanged().flowOn(Dispatchers.Default)

    override suspend fun send(
        code: NearbyPairingCode,
        serverUrl: String,
    ): NearbyPairingAnswer? =
        withContext(Dispatchers.Default) {
            SelectorManager(Dispatchers.Default).use { selector ->
                code.addresses.firstNotNullOfOrNull { address ->
                    try {
                        withTimeoutOrNull(CONNECT_TIMEOUT) { aSocket(selector).tcp().connect(address, code.port) }
                            ?.use { it.ask(code, serverUrl) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        null
                    }
                }
            }
        }

    private suspend fun listen(
        onServer: suspend (serverUrl: String) -> NearbyPairingAnswer,
        onCode: suspend (String?) -> Unit,
    ) {
        val credentials = MutableStateFlow(Credentials(PairingKey.create()))
        SelectorManager(Dispatchers.Default).use { selector ->
            aSocket(selector).tcp().bind("0.0.0.0", 0).use { server ->
                coroutineScope {
                    launch {
                        val port = (server.localAddress as InetSocketAddress).port
                        credentials.collectLatest { current ->
                            // The network can change.
                            while (true) {
                                onCode(NearbyPairingCode.of(current.secret, current.key.id, port, findAddresses())?.toString())
                                delay(RETRY_INTERVAL)
                            }
                        }
                    }
                    answerAll(server, credentials, onServer)
                }
            }
        }
    }

    private suspend fun answerAll(
        server: ServerSocket,
        credentials: MutableStateFlow<Credentials>,
        onServer: suspend (serverUrl: String) -> NearbyPairingAnswer,
    ): Unit =
        coroutineScope {
            val connections = Semaphore(MAX_CONNECTIONS)
            val answering = Mutex()
            while (true) {
                connections.acquire()
                val socket = server.accept()
                launch {
                    try {
                        socket.use { it.answer(credentials, answering, onServer) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        // The connection was lost, or it was something else than a phone.
                    } finally {
                        connections.release()
                    }
                }
            }
        }
}

private suspend fun Socket.ask(
    code: NearbyPairingCode,
    serverUrl: String,
): NearbyPairingAnswer? {
    val request = writeMessage(code.secret, json.encodeToString(ServerRequest(serverUrl, createSecret())))
    openWriteChannel().run {
        writeStringUtf8("$request\n")
        flush()
    }
    val line = withTimeoutOrNull(ANSWER_TIMEOUT) { openReadChannel().readLineStrict(MAX_LINE) } ?: return null
    return PairingKey.verify(code.keyId, request, line)?.let(json::decodeFromString)
}

private suspend fun Socket.answer(
    credentials: MutableStateFlow<Credentials>,
    answering: Mutex,
    onServer: suspend (serverUrl: String) -> NearbyPairingAnswer,
) {
    val line = withTimeoutOrNull(REQUEST_TIMEOUT) { openReadChannel().readLineStrict(MAX_LINE) } ?: return
    val current = credentials.value
    val request = json.decodeFromString<ServerRequest>(readMessage(current.secret, line) ?: return)
    val serverUrl = ServerAnnouncement.cleanUrl(request.serverUrl)
    val answer = when {
        serverUrl == null -> {
            NearbyPairingAnswer.ServerUnreachable
        }

        answering.tryLock() -> {
            try {
                onServer(serverUrl).also {
                    if (it != NearbyPairingAnswer.Busy) credentials.value = Credentials(PairingKey.create())
                }
            } finally {
                answering.unlock()
            }
        }

        else -> {
            NearbyPairingAnswer.Busy
        }
    }
    openWriteChannel().run {
        writeStringUtf8("${current.key.sign(line, json.encodeToString(answer))}\n")
        flushAndClose()
    }
}
