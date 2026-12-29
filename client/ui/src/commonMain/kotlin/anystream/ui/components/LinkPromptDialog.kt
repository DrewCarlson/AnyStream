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
package anystream.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import anystream.presentation.app.LinkPrompt
import anystream.presentation.downloads.signOutText
import anystream.ui.util.arrowKeys
import anystream.ui.util.takesFocus

/** Shows the whole address, because the link could come from someone who wants the password. */
@Composable
internal fun LinkPromptDialog(prompt: LinkPrompt) {
    val currentServer = prompt.currentServer
    AlertDialog(
        onDismissRequest = { if (!prompt.isSigningOut) prompt.onDismiss() },
        modifier = Modifier.arrowKeys(),
        title = { Text(if (currentServer == null) "Sign in to this server?" else "Open on another server?") },
        text = {
            Text(
                buildString {
                    append("This link opens ${prompt.server}")
                    if (currentServer != null) {
                        append(", but you're signed in to $currentServer. If they're the same server, open it here")
                    }
                    append(".\n\nOnly sign in to servers you trust.")
                    signOutText(prompt.downloadCount)?.let { append(" If you sign out, ${it.replaceFirstChar(Char::lowercase)}") }
                },
            )
        },
        confirmButton = {
            // Next to each other they would wrap on phones.
            Column(horizontalAlignment = Alignment.End) {
                val isEnabled = !prompt.isSigningOut
                prompt.onOpenHere?.let { TextButton(onClick = it, enabled = isEnabled) { Text("Open here") } }
                TextButton(onClick = prompt.onSwitchServer, enabled = isEnabled) {
                    Text(
                        when {
                            prompt.isSigningOut -> "Signing out…"
                            currentServer == null -> "Continue"
                            else -> "Sign out and switch"
                        },
                    )
                }
                TextButton(onClick = prompt.onDismiss, modifier = Modifier.takesFocus(isEnabled), enabled = isEnabled) { Text("Cancel") }
            }
        },
    )
}

/** After the code of another device was scanned. */
@Composable
internal fun SignInHintDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.arrowKeys(),
        title = { Text("Sign in here first") },
        text = { Text("To sign in another device, sign in on this one and then scan the code again.") },
        confirmButton = { TextButton(onClick = onDismiss, modifier = Modifier.takesFocus(true)) { Text("OK") } },
    )
}
