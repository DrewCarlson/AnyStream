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
package anystream.presentation.playlist

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile

/** Shows what the user changes about a playlist or collection at once, and sends it in the same order. */
@Stable
internal class ListEdits<T : Any>(
    private val scope: CoroutineScope,
    private val failureMessage: String,
) {
    /** The list with the changes that weren't loaded yet. */
    var edited by mutableStateOf<T?>(null)
    var message by mutableStateOf<String?>(null)

    /** Changes when everything was sent, a reason to load again. */
    var settled by mutableIntStateOf(0)
        private set

    private val requests = Mutex()

    @Volatile
    private var last: T? = null

    val isPending: Boolean get() = last != null

    fun submit(
        result: T,
        request: suspend () -> Unit,
    ) {
        edited = result
        last = result
        // Leaving the screen doesn't take it back.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                requests.withLock {
                    try {
                        request()
                    } catch (_: Throwable) {
                        edited = null
                        message = failureMessage
                    }
                }
                if (last === result) {
                    last = null
                    settled += 1
                }
            }
        }
    }
}
