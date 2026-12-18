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
package anystream.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import anystream.ui.theme.Space
import anystream.ui.util.keepsFocus

/** Tells something between the rows of a group or list, screen readers read it when it appears. */
@Composable
internal fun SettingsMessage(
    text: String,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Space.m, vertical = Space.xs)
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/** What couldn't be loaded, where the rest of the screen still works. */
@Composable
internal fun RetryMessage(
    text: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    isFirst: Boolean = false,
) {
    Column(modifier) {
        SettingsMessage(text, isError = true)
        TextButton(onClick = onRetry, modifier = Modifier.padding(horizontal = Space.xxs).keepsFocus(isFirst)) { Text("Try again") }
    }
}
