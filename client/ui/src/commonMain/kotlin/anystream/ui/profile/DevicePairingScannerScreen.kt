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
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.presentation.pairing.PairingQuestion
import anystream.presentation.pairing.PairingScannerScreenModel
import anystream.presentation.pairing.PairingScannerScreenModel.State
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
        modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
    ) {
        when (val state = model.state) {
            State.Scanning -> Scanner(model.onScanned, insets)

            State.Loading -> CircularProgressIndicator(
                Modifier.align(Alignment.Center).semantics { contentDescription = "Looking for the device" },
            )

            is State.FoundNearby -> FoundNearby(state)

            is State.Asking -> Question(state.question)

            is State.SignedIn -> SignedIn(state)

            is State.Failed -> ErrorState(message = state.reason, onRetry = model.onRetry)
        }
        // Otherwise the device could be signed in although the user has left.
        val isSigningIn = (model.state as? State.Asking)?.question?.isSigningIn == true
        BackHandler(enabled = isSigningIn) {}
        if (!isSigningIn) {
            BackButton(
                onClick = model.onCancelled,
                modifier = Modifier.padding(insets),
                tint = Color.White,
            )
        }
    }
}

@Composable
private fun Scanner(
    onScan: (String) -> Unit,
    insets: PaddingValues,
) {
    QrScanner(onScan = onScan) {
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
}

/** What the page says about one device, in the middle of it. */
@Composable
private fun DevicePage(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .scrollsVertically()
            .padding(horizontal = Space.l, vertical = Space.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Space.m, Alignment.CenterVertically),
        content = content,
    )
}

@Composable
private fun DeviceIcon(icon: ImageVector) {
    Box(
        modifier = Modifier
            .size(88.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun PageTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.headlineSmall,
        textAlign = TextAlign.Center,
        modifier = Modifier.semantics { heading() },
    )
}

@Composable
private fun FoundNearby(state: State.FoundNearby) {
    DevicePage {
        DeviceIcon(Icons.Rounded.Devices)
        PageTitle("A device near you wants to sign in")
        Detail("Only continue if the device is in front of you.")
        PrimaryButton(text = "Continue", onClick = state.onContinue, modifier = Modifier.formWidth().keepsFocus(isFirst = true))
    }
}

@Composable
private fun Question(question: PairingQuestion) {
    val name = question.name ?: question.client
    DevicePage {
        DeviceIcon(deviceIcon(question))
        PageTitle("Sign in this device?")
        if (name != null) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.formWidth()) {
                Text(
                    text = name,
                    style = MaterialTheme.typography.titleLarge,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                question.client?.takeIf { it != name }?.let { Detail(it, maxLines = 1) }
            }
        }
        Text(
            text = "It will be signed in to ${question.serverUrl} as ${question.userName}.",
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.formWidth(),
        )
        if (question.isElsewhere) {
            Row(
                modifier = Modifier
                    .background(MaterialTheme.colorScheme.errorContainer, Corners.medium)
                    .padding(horizontal = Space.m, vertical = Space.s),
                horizontalArrangement = Arrangement.spacedBy(Space.s),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val color = MaterialTheme.colorScheme.onErrorContainer
                Icon(Icons.Rounded.Warning, contentDescription = null, modifier = Modifier.size(20.dp), tint = color)
                Text("This device is in another network.", style = MaterialTheme.typography.bodyMedium, color = color)
            }
        }
        Detail("Only continue if the device is in front of you.")
        PrimaryButton(
            text = "Sign in",
            onClick = question.onConfirm,
            modifier = Modifier.formWidth().keepsFocus(isFirst = true),
            isLoading = question.isSigningIn,
        )
        TextButton(onClick = question.onDecline, enabled = !question.isSigningIn, modifier = Modifier.keepsFocus()) {
            Text("Don't sign in")
        }
    }
}

@Composable
private fun SignedIn(state: State.SignedIn) {
    DevicePage {
        DeviceIcon(Icons.Rounded.Check)
        Text(
            text = state.text,
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics {
                heading()
                liveRegion = LiveRegionMode.Polite
            },
        )
    }
}

@Composable
private fun Detail(
    text: String,
    maxLines: Int = Int.MAX_VALUE,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

private fun deviceIcon(question: PairingQuestion): ImageVector =
    when (question.kind) {
        PairingQuestion.Kind.TV -> Icons.Rounded.Tv
        PairingQuestion.Kind.PHONE -> Icons.Rounded.Smartphone
        PairingQuestion.Kind.COMPUTER -> Icons.Rounded.Computer
        PairingQuestion.Kind.OTHER -> Icons.Rounded.Devices
    }
