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
package anystream.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import anystream.ui.theme.Space
import anystream.ui.util.scrollsWithKeys

/** Between the text and the ring around it. */
private val FOCUS_SPACE = 8.dp

/**
 * Something to read.
 *
 * @param share how much of something it is, as a bar. The [details] tell it as well.
 * @param action at the end, with space around its text or icon.
 */
@Composable
internal fun InfoRow(
    title: String,
    details: List<String>,
    modifier: Modifier = Modifier,
    problem: String? = null,
    isFirst: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    share: Float? = null,
    action: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = ROW_HEIGHT)
            .padding(start = Space.m - FOCUS_SPACE, end = if (action == null) Space.m - FOCUS_SPACE else Space.xxs),
        horizontalArrangement = Arrangement.spacedBy(if (action == null) Space.m - FOCUS_SPACE else Space.xs - FOCUS_SPACE),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) Box(Modifier.padding(start = FOCUS_SPACE)) { leading() }
        Column(
            modifier = Modifier
                .weight(1f)
                .scrollsWithKeys(isFirst)
                .semantics(mergeDescendants = true) {}
                .padding(horizontal = FOCUS_SPACE, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            details.forEach {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            share?.let { ShareBar(it, isProblem = problem != null) }
            problem?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
        }
        action?.invoke()
    }
}

@Composable
private fun ShareBar(
    share: Float,
    isProblem: Boolean,
) = MaterialTheme.colorScheme.run {
    LinearProgressIndicator(
        progress = { share },
        color = if (isProblem) error else onSurfaceVariant,
        trackColor = surfaceContainerHighest,
        drawStopIndicator = {},
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp).clearAndSetSemantics {},
    )
}
