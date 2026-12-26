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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import anystream.presentation.pairing.PairingScannerScreenModel
import anystream.ui.components.BackButton
import anystream.ui.components.ErrorState
import anystream.ui.components.QrScanner
import anystream.ui.theme.Corners
import anystream.ui.theme.Space

@Composable
fun DevicePairingScannerScreen(
    model: PairingScannerScreenModel,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.fillMaxSize(),
    ) {
        QrScanner(
            onScan = model.onScanned,
            isEnabled = !model.hasFailed,
        )
        if (model.hasFailed) {
            ErrorState(
                message = "Couldn't pair the device. Its code may have expired.",
                onRetry = model.onRetry,
                modifier = Modifier.background(MaterialTheme.colorScheme.background),
            )
        } else {
            Text(
                text = "Scan the code on the other device",
                style = MaterialTheme.typography.titleSmall,
                color = Color.White,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(Space.l)
                    .background(Color.Black.copy(alpha = 0.6f), Corners.full)
                    .padding(horizontal = Space.m, vertical = Space.s),
            )
        }
        BackButton(
            onClick = model.onCancelled,
            modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
            tint = Color.White,
        )
    }
}
