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
package anystream.presentation.pairing

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.pairing.NearbyPairing
import anystream.client.pairing.NearbyPairingAnswer
import anystream.client.pairing.NearbyPairingCode
import anystream.models.api.CreateSessionResponse
import anystream.models.api.PairingLink
import anystream.models.api.toServerAddress
import anystream.presentation.core.Presenter
import anystream.presentation.pairing.PairingScannerScreenModel.State
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlin.time.Duration.Companion.seconds

/** @param link what the app was opened with, null to scan a code. */
data class PairingScannerScreenProps(
    val link: String? = null,
    val onPairingCompleted: () -> Unit,
    val onPairingCancelled: () -> Unit,
)

private const val REFUSED = "Couldn't sign in the device. Its code may have expired."
private const val EXPIRED = "This code has expired."
private const val UNKNOWN = "This code isn't for signing in a device."
private const val UNSUPPORTED = "This code doesn't work with this version of the app."
private const val BUSY = "This device is already being signed in."
private const val UNREACHABLE =
    "Couldn't reach the device. Connect your phone to the same network, or enter your server's address on the device."
private const val MAX_NAME_LENGTH = 64

/** How long the user sees that it worked. */
private val RESULT_TIME = 2.seconds

private fun serverUnreachable(serverUrl: String) = "The device couldn't connect to $serverUrl. This address may only work on your phone."

private fun otherServer(server: String) = "This code belongs to another server: ${server.substringAfter("://")}"

/** What was scanned, or what a link has. */
private data class ScannedCode(
    val text: String,
    val isLink: Boolean,
)

private class PairingFailure(
    val reason: String,
) : Exception(reason)

/** Never signs in a device before the user has confirmed it, and only ever asks the server where the user is signed in. */
@SingleIn(AppScope::class)
@Inject
class PairingScannerScreenPresenter(
    private val client: AnyStreamClient,
    private val nearbyPairing: NearbyPairing,
) : Presenter<PairingScannerScreenProps, PairingScannerScreenModel> {
    @Composable
    override fun model(props: PairingScannerScreenProps): PairingScannerScreenModel {
        val currentProps by rememberUpdatedState(props)
        var scanned by remember(props.link) { mutableStateOf(props.link?.let { ScannedCode(it, isLink = true) }) }
        var state by remember(props.link) { mutableStateOf(if (props.link == null) State.Scanning else State.Loading) }

        // Read here, or an effect that is about to be replaced could already ask about the next code.
        val current = scanned
        LaunchedEffect(current) {
            val code = current ?: return@LaunchedEffect
            try {
                val result = pair(code) { state = it }
                if (result.isDeclined) {
                    currentProps.onPairingCancelled()
                } else {
                    state = State.SignedIn(result.name)
                    delay(RESULT_TIME)
                    currentProps.onPairingCompleted()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: PairingFailure) {
                state = State.Failed(e.reason)
            } catch (_: Throwable) {
                state = State.Failed(REFUSED)
            }
        }

        return PairingScannerScreenModel(
            state = state,
            onRetry = {
                scanned = null
                state = State.Scanning
            },
            onScanned = { text ->
                // The code is usually still in front of the camera.
                if (scanned == null) {
                    scanned = ScannedCode(text, isLink = false)
                    state = State.Loading
                }
            },
            onCancelled = props.onPairingCancelled,
        )
    }

    private class Result(
        val name: String?,
        val isDeclined: Boolean,
    )

    private suspend fun pair(
        scanned: ScannedCode,
        onState: (State) -> Unit,
    ): Result {
        val code = if (NearbyPairingCode.isNearby(scanned.text)) {
            findNearby(scanned, onState)
        } else {
            PairingLink.findCode(scanned.text) ?: throw PairingFailure(UNKNOWN)
        }
        val serverUrl = client.core.serverUrl.orEmpty()
        val device = client.user.findPairingDevice(code) ?: run {
            val server = PairingLink.parse(scanned.text)?.server
            throw PairingFailure(if (server == null || server == serverUrl.toServerAddress()) EXPIRED else otherServer(server))
        }
        val user = client.user.user
            .filterNotNull()
            .first()
        val answer = CompletableDeferred<Boolean>()
        val question = PairingQuestion(
            name = device.name?.let(::plainText),
            client = device.client?.let(::plainText),
            isElsewhere = device.isElsewhere,
            serverUrl = serverUrl,
            userName = user.displayName,
            isSigningIn = false,
            onConfirm = { answer.complete(true) },
            onDecline = { answer.complete(false) },
        )
        onState(State.Asking(question))
        val name = question.name ?: question.client
        if (!answer.await()) {
            onState(State.Loading)
            decline(code)
            return Result(name, isDeclined = true)
        }
        onState(State.Asking(question.copy(isSigningIn = true)))
        val response = client.user.login(user.username, code, pairing = true)
        if (response !is CreateSessionResponse.Success) throw PairingFailure(REFUSED)
        return Result(name, isDeclined = false)
    }

    /** Tells a device without a server where the user is signed in, and gives the code that it has got there. */
    private suspend fun findNearby(
        scanned: ScannedCode,
        onState: (State) -> Unit,
    ): String {
        val device = NearbyPairingCode.parse(scanned.text) ?: throw PairingFailure(UNSUPPORTED)
        if (scanned.isLink) {
            // Otherwise any page could make the phone connect to something in its network.
            val isWanted = CompletableDeferred<Unit>()
            onState(State.FoundNearby { isWanted.complete(Unit) })
            isWanted.await()
        }
        onState(State.Loading)
        val serverUrl = client.core.serverUrl.orEmpty()
        return when (val answer = nearbyPairing.send(device, serverUrl)) {
            is NearbyPairingAnswer.Waiting -> PairingLink.findCode(answer.pairingCode) ?: throw PairingFailure(UNKNOWN)
            NearbyPairingAnswer.ServerUnreachable -> throw PairingFailure(serverUnreachable(serverUrl))
            NearbyPairingAnswer.Busy -> throw PairingFailure(BUSY)
            null -> throw PairingFailure(UNREACHABLE)
        }
    }

    /** Without an answer the device isn't signed in either. */
    private suspend fun decline(code: String) {
        try {
            client.user.declinePairing(code)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Its code just ends.
        }
    }
}

/** Whoever shows the code chooses the names. */
private fun plainText(name: String): String? =
    name
        .map { if (it.isISOControl() || it.category in HIDDEN_CHARACTERS) ' ' else it }
        .joinToString("")
        .replace(SPACES, " ")
        .trim()
        .take(MAX_NAME_LENGTH)
        .ifEmpty { null }

private val SPACES = Regex(" {2,}")
private val HIDDEN_CHARACTERS = setOf(CharCategory.FORMAT, CharCategory.LINE_SEPARATOR, CharCategory.PARAGRAPH_SEPARATOR)
