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
package anystream.presentation.downloads

import anystream.client.downloads.DownloadException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** @param onError gets what the user should know when [task] fails. */
internal fun CoroutineScope.launchDownloadTask(
    onError: (String) -> Unit,
    task: suspend () -> Unit,
) = launch {
    try {
        task()
    } catch (e: CancellationException) {
        throw e
    } catch (e: DownloadException) {
        onError(e.message)
    } catch (e: Exception) {
        println("[downloads] failed: $e")
        onError("Something went wrong on this device. Try again.")
    }
}
