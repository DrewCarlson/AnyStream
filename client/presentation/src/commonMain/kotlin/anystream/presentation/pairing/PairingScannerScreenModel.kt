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

import anystream.presentation.core.ScreenModel

/** What the user has to confirm before a device is signed in. */
data class PairingQuestion(
    /** What the device calls itself, or null when it isn't known. It can be anything, so it is only shown as text in one line. */
    val name: String?,
    val client: String?,
    /** Whether it is certainly in another network. */
    val isElsewhere: Boolean,
    /** What it would get access to. */
    val serverUrl: String,
    val userName: String,
    /** Whether the user has confirmed it. */
    val isSigningIn: Boolean,
    val onConfirm: () -> Unit,
    /** Also tells the device. Leaving the screen decides nothing, its code just ends. */
    val onDecline: () -> Unit,
) {
    enum class Kind { TV, PHONE, COMPUTER, OTHER }

    /** Only for a picture. */
    val kind: Kind
        get() {
            val text = "$name $client"
            return when {
                "TV" in text || "Chromecast" in text -> Kind.TV
                "iPhone" in text || "iPad" in text || "iOS" in text || "Android" in text -> Kind.PHONE
                "Desktop" in text || "macOS" in text || "Windows" in text || "Linux" in text || "ChromeOS" in text -> Kind.COMPUTER
                else -> Kind.OTHER
            }
        }
}

data class PairingScannerScreenModel(
    val state: State = State.Scanning,
    val onRetry: () -> Unit = {},
    val onScanned: (String) -> Unit = {},
    val onCancelled: () -> Unit = {},
) : ScreenModel {
    sealed interface State {
        /** The camera looks for a code. */
        data object Scanning : State

        /** A link wants the app to look for a device in the network, which only happens after [onContinue]. */
        data class FoundNearby(
            val onContinue: () -> Unit,
        ) : State

        data object Loading : State

        data class Asking(
            val question: PairingQuestion,
        ) : State

        data class SignedIn(
            val name: String?,
        ) : State {
            val text: String get() = if (name == null) "The device is signed in" else "$name is signed in"
        }

        data class Failed(
            val reason: String,
        ) : State
    }
}
