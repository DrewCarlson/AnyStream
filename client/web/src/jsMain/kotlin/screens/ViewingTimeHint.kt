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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.api.PlaybackSessionHandle
import anystream.client.viewingTimeHints
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlin.time.Duration.Companion.seconds

private val HINT_TIME = 10.seconds

/** What users with a limited viewing time have to know now, null most of the time. */
@Composable
internal fun rememberViewingTimeHint(session: PlaybackSessionHandle?): String? {
    var hint by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(session) {
        session?.viewingMinutesLeft?.viewingTimeHints()?.collectLatest {
            hint = it
            delay(HINT_TIME)
            hint = null
        }
    }
    return hint
}
