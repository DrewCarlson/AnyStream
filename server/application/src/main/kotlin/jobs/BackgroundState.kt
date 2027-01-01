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
package anystream.jobs

import anystream.models.MediaLinkId
import anystream.models.api.ActivityWaitingReason
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.time.Clock
import kotlin.time.Instant

/** Of those that succeeded and of those that failed. Each change copies them. */
private const val MAX_FINISHED = 100

/** What is done and left of one kind of work in the background. */
data class BackgroundState(
    /** Files that were processed since there was nothing to do the last time, also those that failed. */
    val done: Int = 0,
    /** Null while it isn't known. */
    val total: Int? = null,
    /** The names of the files that are processed right now. */
    val current: List<String> = emptyList(),
    /** The same ones, in any order. */
    val currentFiles: List<MediaLinkId> = emptyList(),
    /** Only when nothing is processed meanwhile. */
    val waiting: ActivityWaitingReason? = null,
    val waitingUntil: Instant? = null,
    /** Null when there is nothing to do. */
    val startedAt: Instant? = null,
    /** Since the start of the server, like [failed]. */
    val succeeded: Int = 0,
    val failed: Int = 0,
    /** The last ones of each result since then, the oldest first. Many that succeed don't push out those that failed. */
    val finished: List<FinishedFile> = emptyList(),
)

data class FinishedFile(
    val id: MediaLinkId,
    val isSuccessful: Boolean,
    val finishedAt: Instant,
)

/** Counts what is done from the time when there is something to do until nothing is left. */
internal class WorkMeter(
    private val clock: Clock = Clock.System,
) {
    private val mutableState = MutableStateFlow(BackgroundState())
    val state: StateFlow<BackgroundState> = mutableState.asStateFlow()

    /**
     * @param left Files that have to be processed, with the current ones.
     * @param isTotalKnown Whether [left] contains all of them.
     * @param canFindMore Whether the work isn't over yet, even when [left] is 0.
     * @param file The one with the [result], if it is known.
     * @param result Of a file that was finished with this change, whether it succeeded.
     */
    fun update(
        left: Int,
        current: List<String> = emptyList(),
        currentFiles: List<MediaLinkId> = emptyList(),
        waiting: ActivityWaitingReason? = null,
        waitingUntil: Instant? = null,
        isTotalKnown: Boolean = true,
        canFindMore: Boolean = false,
        result: Boolean? = null,
        file: MediaLinkId? = null,
    ) = mutableState.update { state ->
        val counted = state.copy(
            done = if (result == null) state.done else state.done + 1,
            succeeded = if (result == true) state.succeeded + 1 else state.succeeded,
            failed = if (result == false) state.failed + 1 else state.failed,
            finished = if (result == null || file == null) {
                state.finished
            } else {
                state.finished.withLimit(FinishedFile(file, result, clock.now()))
            },
        )
        val hasWork = left > 0 || current.isNotEmpty() || (canFindMore && state.startedAt != null)
        if (hasWork) {
            counted.copy(
                total = if (isTotalKnown) counted.done + left else null,
                current = current,
                currentFiles = currentFiles,
                waiting = waiting.takeIf { current.isEmpty() },
                waitingUntil = waitingUntil.takeIf { current.isEmpty() },
                startedAt = state.startedAt ?: clock.now(),
            )
        } else {
            BackgroundState(succeeded = counted.succeeded, failed = counted.failed, finished = counted.finished)
        }
    }

    private fun List<FinishedFile>.withLimit(added: FinishedFile): List<FinishedFile> {
        val isFull = count { it.isSuccessful == added.isSuccessful } >= MAX_FINISHED
        val oldest = if (isFull) indexOfFirst { it.isSuccessful == added.isSuccessful } else -1
        return filterIndexed { index, _ -> index != oldest } + added
    }
}

/** Discs are named after the folder around them, like in the library. */
internal fun fileNameOf(path: String): String {
    val names = path.split('/', '\\').filter(String::isNotEmpty)
    val isDisc = names.size > 1 && names.last().uppercase().let { it == "VIDEO_TS" || it == "BDMV" }
    return (if (isDisc) names[names.size - 2] else names.lastOrNull()) ?: path
}
