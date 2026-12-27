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
package anystream.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import anystream.presentation.pairing.NearbyDevice
import anystream.presentation.pairing.PairingScannerScreenModel
import anystream.ui.components.BackButton
import anystream.ui.components.ErrorState
import anystream.ui.components.PrimaryButton
import anystream.ui.components.QrScanner
import anystream.ui.login.formWidth
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.BackHandler
import anystream.ui.util.keepsFocus
import anystream.ui.util.scrollsVertically

@Composable
fun DevicePairingScannerScreen(
    model: PairingScannerScreenModel,
    modifier: Modifier = Modifier,
) {
    // What is around it has used them up, but this is behind the bars of the system.
    val insets = WindowInsets.safeDrawing.asPaddingValues()
    Box(
        modifier = modifier.fillMaxSize(),
    ) {
        QrScanner(
            onScan = model.onScanned,
            isEnabled = !model.hasFailed && model.device == null,
        ) {
            Text(
                text = "Scan the code on the other device",
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(insets)
                    .padding(Space.l)
                    .background(Color.Black.copy(alpha = 0.6f), Corners.full)
                    .padding(horizontal = Space.m, vertical = Space.s),
            )
        }
        val failure = model.failure
        val device = model.device
        if (failure != null) {
            ErrorState(
                message = failure,
                onRetry = model.onRetry,
                modifier = Modifier.background(MaterialTheme.colorScheme.background),
            )
        } else if (device != null) {
            Confirmation(device)
        }
        BackButton(
            onClick = model.onCancelled,
            modifier = Modifier.padding(insets),
            tint = Color.White,
        )
    }
}

@Composable
private fun Confirmation(device: NearbyDevice) {
    BackHandler(enabled = !device.isSigningIn, onBack = device.onCancel)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .scrollsVertically()
            .padding(horizontal = Space.l, vertical = Space.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Space.m, Alignment.CenterVertically),
    ) {
        Text(
            text = "Sign in this device?",
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = "It will be signed in to ${device.serverUrl} as ${device.userName}.",
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.formWidth(),
        )
        Text(
            text = "Only continue if the code is on a device in front of you.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.formWidth(),
        )
        PrimaryButton(
            text = "Sign in",
            onClick = device.onConfirm,
            modifier = Modifier.formWidth().keepsFocus(isFirst = true),
            isLoading = device.isSigningIn,
        )
        TextButton(onClick = device.onCancel, enabled = !device.isSigningIn, modifier = Modifier.keepsFocus()) { Text("Cancel") }
    }
}
