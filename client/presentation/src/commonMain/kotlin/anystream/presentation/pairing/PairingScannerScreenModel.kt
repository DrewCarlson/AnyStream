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

/** A device that doesn't know the server yet. */
data class NearbyDevice(
    /** What it would get access to. */
    val serverUrl: String,
    val userName: String,
    /** Whether the user has confirmed it, and it is being signed in. */
    val isSigningIn: Boolean,
    val onConfirm: () -> Unit,
    val onCancel: () -> Unit,
)

data class PairingScannerScreenModel(
    /** What went wrong. */
    val failure: String? = null,
    val device: NearbyDevice? = null,
    val onRetry: () -> Unit = {},
    val onScanned: (String) -> Unit = {},
    val onCancelled: () -> Unit = {},
) : ScreenModel {
    val hasFailed: Boolean get() = failure != null
}
