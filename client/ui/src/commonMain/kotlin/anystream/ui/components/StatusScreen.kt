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
package anystream.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.util.keepsFocus
import anystream.ui.util.scrollsVertically

private const val RETRY_LABEL = "Try again"

/** In milliseconds. */
private const val SPINNER_DELAY = 300

/** Shows a spinner, or [message] with an optional button. Where the content is known better, see [EmptyState] and [ErrorState]. */
@Composable
internal fun StatusScreen(
    modifier: Modifier = Modifier,
    message: String? = null,
    actionLabel: String = RETRY_LABEL,
    onRetry: (() -> Unit)? = null,
    onDownloadsClick: (() -> Unit)? = null,
) {
    if (message == null) {
        StateColumn(modifier) { Spinner() }
    } else {
        MessageState(message, icon = null, actionLabel, onRetry, modifier, onDownloadsClick)
    }
}

/** It stays invisible for a moment, because most screens are loaded before anybody has to wait. */
@Composable
private fun Spinner() {
    val alpha = remember { Animatable(0f) }
    LaunchedEffect(Unit) { alpha.animateTo(1f, tween(Motion.STANDARD, delayMillis = SPINNER_DELAY)) }
    CircularProgressIndicator(
        Modifier.graphicsLayer { this.alpha = alpha.value }.semantics { contentDescription = "Loading" },
    )
}

/** Nothing is here yet, or nothing fits. [message] is one sentence, and the action leads on. */
@Composable
internal fun EmptyState(
    message: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    actionLabel: String = "",
    onAction: (() -> Unit)? = null,
) = MessageState(message, icon, actionLabel, onAction, modifier)

/**
 * @param message what happened.
 * @param onDownloadsClick when there is something on this device to watch instead.
 * @param other what can be done when trying again doesn't help.
 */
@Composable
internal fun ErrorState(
    message: String,
    onRetry: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onDownloadsClick: (() -> Unit)? = null,
    other: MenuAction? = null,
) = MessageState(message, Icons.Rounded.ErrorOutline, RETRY_LABEL, onRetry, modifier, onDownloadsClick, other)

@Composable
private fun MessageState(
    message: String,
    icon: ImageVector?,
    actionLabel: String,
    onAction: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onDownloadsClick: (() -> Unit)? = null,
    other: MenuAction? = null,
) {
    StateColumn(modifier) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(48.dp))
        }
        Text(
            text = message,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 480.dp).semantics { liveRegion = LiveRegionMode.Polite },
        )
        if (onAction != null) {
            Button(onClick = onAction, modifier = Modifier.keepsFocus(isFirst = true)) { Text(actionLabel) }
        }
        if (onDownloadsClick != null) {
            TextButton(onClick = onDownloadsClick, modifier = Modifier.keepsFocus()) { Text("Open Saved") }
        }
        if (other != null) {
            TextButton(onClick = other.onClick, modifier = Modifier.keepsFocus()) { Text(other.label) }
        }
    }
}

/** Scrolls when large text doesn't fit, unless it is part of a list that already does. */
@Composable
private fun StateColumn(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    BoxWithConstraints(modifier) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(if (constraints.hasBoundedHeight) Modifier.scrollsVertically() else Modifier)
                .padding(Space.l),
            verticalArrangement = Arrangement.spacedBy(Space.m, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) { content() }
    }
}
