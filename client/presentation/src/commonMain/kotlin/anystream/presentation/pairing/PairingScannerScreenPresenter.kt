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
package anystream.presentation.pairing

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.pairing.NearbyPairing
import anystream.client.pairing.NearbyPairingAnswer
import anystream.client.pairing.NearbyPairingCode
import anystream.models.api.CreateSessionResponse
import anystream.presentation.core.Presenter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

data class PairingScannerScreenProps(
    val onPairingCompleted: () -> Unit,
    val onPairingCancelled: () -> Unit,
)

private const val REFUSED = "Couldn't pair the device. Its code may have expired."
private const val UNSUPPORTED = "This code doesn't work with this version of the app."
private const val BUSY = "This device is already being signed in."
private const val UNREACHABLE =
    "Couldn't reach the device. Connect your phone to the same network, or enter your server's address on the device."

private fun serverUnreachable(serverUrl: String) = "The device couldn't connect to $serverUrl. This address may only work on your phone."

@SingleIn(AppScope::class)
@Inject
class PairingScannerScreenPresenter(
    private val client: AnyStreamClient,
    private val nearbyPairing: NearbyPairing,
) : Presenter<PairingScannerScreenProps, PairingScannerScreenModel> {
    @Composable
    override fun model(props: PairingScannerScreenProps): PairingScannerScreenModel {
        var scannedCode by remember { mutableStateOf<String?>(null) }
        var nearbyCode by remember { mutableStateOf<NearbyPairingCode?>(null) }
        var isConfirmed by remember { mutableStateOf(false) }
        var failure by remember { mutableStateOf<String?>(null) }

        fun reset() {
            scannedCode = null
            nearbyCode = null
            isConfirmed = false
            failure = null
        }

        LaunchedEffect(scannedCode) {
            val code = scannedCode ?: return@LaunchedEffect
            failure = attempt { approve(code) }
            if (failure == null) props.onPairingCompleted()
        }
        LaunchedEffect(nearbyCode, isConfirmed) {
            val code = nearbyCode?.takeIf { isConfirmed } ?: return@LaunchedEffect
            val serverUrl = client.core.serverUrl.orEmpty()
            failure = attempt {
                when (val answer = nearbyPairing.send(code, serverUrl)) {
                    is NearbyPairingAnswer.Waiting -> approve(answer.pairingCode)
                    NearbyPairingAnswer.ServerUnreachable -> serverUnreachable(serverUrl)
                    NearbyPairingAnswer.Busy -> BUSY
                    null -> UNREACHABLE
                }
            }
            if (failure == null) props.onPairingCompleted()
        }

        return PairingScannerScreenModel(
            failure = failure,
            device = nearbyCode?.let {
                NearbyDevice(
                    serverUrl = client.core.serverUrl.orEmpty(),
                    userName = client.user
                        .authedUser()
                        ?.displayName
                        .orEmpty(),
                    isSigningIn = isConfirmed,
                    onConfirm = { isConfirmed = true },
                    // The code is usually still in front of the camera.
                    onCancel = props.onPairingCancelled,
                )
            },
            onRetry = ::reset,
            onScanned = { data ->
                if (scannedCode == null && nearbyCode == null && failure == null) {
                    if (NearbyPairingCode.isNearby(data)) {
                        nearbyCode = NearbyPairingCode.parse(data)
                        if (nearbyCode == null) failure = UNSUPPORTED
                    } else {
                        scannedCode = data
                    }
                }
            },
            onCancelled = props.onPairingCancelled,
        )
    }

    /** Null when it worked. */
    private suspend fun approve(pairingCode: String): String? {
        val user = client.user.user
            .filterNotNull()
            .first()
        val response = client.user.login(user.username, pairingCode, pairing = true)
        return if (response is CreateSessionResponse.Success) null else REFUSED
    }

    private suspend fun attempt(block: suspend () -> String?): String? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            REFUSED
        }
}
