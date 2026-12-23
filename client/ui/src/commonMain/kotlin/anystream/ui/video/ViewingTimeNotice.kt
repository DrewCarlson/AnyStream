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
package anystream.ui.video

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import anystream.ui.theme.Space
import anystream.ui.together.NoticeBubble
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlin.time.Duration.Companion.seconds

private val HINT_TIME = 10.seconds

/** Shows each of the [hints] for some seconds. */
@Composable
internal fun ViewingTimeNotice(
    hints: Flow<String>,
    isVisible: Boolean,
    modifier: Modifier = Modifier,
) {
    var hint by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(hints) {
        hints.collectLatest {
            hint = it
            delay(HINT_TIME)
            hint = null
        }
    }
    // Below the messages about watching together.
    hint?.takeIf { isVisible }?.let {
        NoticeBubble(it, modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(top = 120.dp, start = Space.m, end = Space.m))
    }
}
