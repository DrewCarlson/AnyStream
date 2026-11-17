/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import anystream.presentation.pairing.PairingScannerScreenModel
import anystream.ui.components.BackButton
import anystream.ui.components.QrScanner
import anystream.ui.components.StatusScreen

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
        )
        if (model.hasFailed) {
            StatusScreen(
                modifier = Modifier
                    .background(MaterialTheme.colorScheme.background)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                message = "Couldn't pair the device. Its code may have expired.",
                onRetry = model.onRetry,
            )
        }
        BackButton(
            onClick = model.onCancelled,
            modifier = Modifier.padding(WindowInsets.statusBars.asPaddingValues()),
            tint = Color.White,
        )
    }
}
