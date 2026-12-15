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
package anystream.state

import anystream.components.ToastLevel
import anystream.components.Toaster
import anystream.components.media.count
import anystream.models.MetadataId
import anystream.models.api.BulkAction
import anystream.models.api.BulkActionResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Changes several titles with one request and tells how it went. */
internal class BulkChanges(
    private val scope: CoroutineScope,
    private val send: suspend (BulkAction, List<MetadataId>, target: String?) -> BulkActionResponse,
    private val toaster: Toaster,
) {
    /** Shows it at once in [states], which also tells what failed. */
    fun setWatched(
        ids: Set<MetadataId>,
        isWatched: Boolean,
        states: WatchStates,
    ) {
        states.setWatched(ids, isWatched) {
            val response = send(if (isWatched) BulkAction.WATCHED else BulkAction.UNWATCHED, ids.toList(), null)
            showDone(response) { "Marked $it as ${if (isWatched) "watched" else "unwatched"}" }
            response.unchanged
        }
    }

    /** @param done and [failure] get a text like "3 titles". */
    fun change(
        action: BulkAction,
        ids: Set<MetadataId>,
        done: (String) -> String,
        failure: (String) -> String,
        findTarget: suspend () -> String? = { null },
    ) {
        scope.launch {
            val unchanged = try {
                val response = send(action, ids.toList(), findTarget())
                showDone(response, done)
                response.unchanged
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                ids
            }
            if (unchanged.isNotEmpty()) toaster.show(failure(count(unchanged.size, "title")), ToastLevel.Error)
        }
    }

    private fun showDone(
        response: BulkActionResponse,
        text: (String) -> String,
    ) {
        if (response.changed > 0) toaster.show(text(count(response.changed, "title")), ToastLevel.Success)
    }
}
