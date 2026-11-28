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
package anystream.client

import anystream.client.downloads.Downloads
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Ends the session of the user and deletes their downloads, also when the screen that started it is left. */
@SingleIn(AppScope::class)
@Inject
class SignOut(
    private val client: AnyStreamClient,
    private val downloads: Downloads? = null,
) {
    private val _isRunning = MutableStateFlow(false)

    /** What was played offline is sent before, which can take some seconds. */
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    fun start() {
        if (!_isRunning.compareAndSet(expect = false, update = true)) return
        client.core.scope.launch {
            try {
                downloads?.removeAll()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                println("[downloads] failed to remove them: $e")
            } finally {
                _isRunning.value = false
            }
            client.user.logout()
        }
    }
}
