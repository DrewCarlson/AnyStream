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
package anystream.models.api

import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.ProblemCode
import anystream.models.TolerantEnumSerializer
import kotlinx.serialization.Serializable
import kotlin.time.Instant

/** Everything the server works on, in the order in which it is shown. A newer one replaces all of it. */
@Serializable
data class ActivitySnapshot(
    /** Higher than that of all earlier ones since the server was started. */
    val revision: Long,
    val tasks: List<ActivityTask> = emptyList(),
    /** How many files need a decision of somebody. */
    val attentionCount: Int = 0,
    /** When the newest of them was found. */
    val attentionAt: Instant? = null,
    /** Whether work that isn't urgent is paused, until [pausedUntil] or until somebody resumes it. */
    val isPaused: Boolean = false,
    val pausedUntil: Instant? = null,
    /** When the newest entry of the history was added or changed, so that a list of them is loaded again. */
    val historyAt: Instant? = null,
)

/** One kind of work, no matter how many files are processed at the same time. */
@Serializable
data class ActivityTask(
    /** Never depends on a job, such as `scan:<libraryId>`, `previews` or `task:backup`. */
    val id: String,
    /** Null when only newer versions know it. */
    @Serializable(with = ActivityKindSerializer::class)
    val kind: ActivityKind?,
    @Serializable(with = ActivityStateSerializer::class)
    val state: ActivityState?,
    /** Of [ActivityKind.SERVER_TASK], the clients name the others. */
    val name: String? = null,
    val libraryId: LibraryId? = null,
    val libraryName: String? = null,
    val done: Int = 0,
    /** Null until it is known. Never less than [done]. */
    val total: Int? = null,
    /** Files or titles that are processed right now, at most four. */
    val current: List<String> = emptyList(),
    /** The same ones with what else is known about them. Empty from older servers. */
    val currentItems: List<ActivityItem> = emptyList(),
    /** Can be null although it waits, when only newer versions know the reason. */
    @Serializable(with = ActivityWaitingReasonSerializer::class)
    val waiting: ActivityWaitingReason? = null,
    val waitingUntil: Instant? = null,
    /** Only when it can be told reliably. */
    val secondsLeft: Long? = null,
    val canCancel: Boolean = false,
    /** Whether a waiting one can be tried right away. */
    val canRetry: Boolean = false,
    /** Whether a user has started it. */
    val isRequested: Boolean = false,
    /** Only when it isn't [done] of [total], as the bar waits instead of going back when more work is found. */
    val shownProgress: Float? = null,
    val startedAt: Instant,
) {
    /** Whether there are details of the single files or titles. */
    val hasItems: Boolean get() = kind != null && kind != ActivityKind.SERVER_TASK

    val left: Int? get() = total?.let { (it - done).coerceAtLeast(0) }

    /** From 0 to 1. */
    val progress: Float? get() = shownProgress ?: total?.takeIf { it > 0 }?.let { (done.toFloat() / it).coerceIn(0f, 1f) }
}

/** In the order in which they are shown. */
enum class ActivityKind { SCAN, DOWNLOAD, IMPORT, METADATA, PREVIEWS, MARKERS, LOUDNESS, OPTIMIZE, SERVER_TASK }

enum class ActivityState {
    RUNNING,
    WAITING,

    /** Shown for a few seconds before the task disappears. */
    DONE,
}

enum class ActivityWaitingReason {
    /** Players need the processor. */
    TRANSCODING,

    /** The metadata service doesn't answer or asked to wait. */
    PROVIDER,
    SCHEDULE,
    DISK_FULL,
    PAUSED,

    /** The download client doesn't answer. */
    DOWNLOAD_CLIENT,

    /** Somebody plays the file that is replaced. */
    FILE_IN_USE,

    /** The disk of a library is missing. */
    LIBRARY,
}

@Serializable
data class ActivityPauseRequest(
    val isPaused: Boolean,
    /** Null until somebody resumes it. */
    val until: Instant? = null,
)

/** Finished work, one entry for everything that was done in a row. */
@Serializable
data class ActivityHistoryEntry(
    val id: Long,
    @Serializable(with = ActivityKindSerializer::class)
    val kind: ActivityKind?,
    val name: String? = null,
    val libraryName: String? = null,
    @Serializable(with = ActivityResultSerializer::class)
    val result: ActivityResult?,
    /** Files or titles that were processed. */
    val done: Int = 0,
    val added: Int = 0,
    val updated: Int = 0,
    val removed: Int = 0,
    val failed: Int = 0,
    val startedAt: Instant,
    val finishedAt: Instant,
    /** How many of its files or titles are still known, 0 for everything older servers did. */
    val itemCount: Int = 0,
    /** The only one of them, null when there are more. */
    val item: ActivityItem? = null,
)

/** A file or title that some work is about. */
@Serializable
data class ActivityItem(
    /** The name of the file when nothing else is known about it. */
    val title: String,
    /** Which part of the title it is, like an episode. */
    val detail: String? = null,
    /** Null when it is the [title], or not about a file. */
    val fileName: String? = null,
    @Serializable(with = MediaKindSerializer::class)
    val mediaKind: MediaKind? = null,
    /** All of them when the title is in several. */
    val libraryName: String? = null,
    /** Null when only newer versions know it. */
    @Serializable(with = ActivityItemStateSerializer::class)
    val state: ActivityItemState?,
    @Serializable(with = ProblemCodeSerializer::class)
    val problem: ProblemCode? = null,
    /** What went wrong, for whoever looks for the reason. */
    val message: String? = null,
    /** When it was finished. */
    val finishedAt: Instant? = null,
)

/** In the order in which they are shown. */
enum class ActivityItemState { RUNNING, WAITING, FAILED, DONE }

/** The items of a task or of an entry of the history, in the order of their state. Of the finished ones only the last. */
@Serializable
data class ActivityItemsResponse(
    val items: List<ActivityItem> = emptyList(),
)

enum class ActivityResult { DONE, FAILED, CANCELLED }

@Serializable
data class ActivityHistoryPage(
    val entries: List<ActivityHistoryEntry> = emptyList(),
    /** Null when there are no older ones. */
    val nextBefore: Long? = null,
)

/** A file of which something couldn't be prepared. It can be played anyway. */
@Serializable
data class ActivityFailure(
    val mediaLinkId: MediaLinkId,
    @Serializable(with = ActivityKindSerializer::class)
    val kind: ActivityKind?,
    val fileName: String,
    val libraryName: String? = null,
    val message: String? = null,
    val failedAt: Instant,
)

internal object ActivityKindSerializer : TolerantEnumSerializer<ActivityKind>(ActivityKind.entries)

internal object ActivityItemStateSerializer : TolerantEnumSerializer<ActivityItemState>(ActivityItemState.entries)

internal object MediaKindSerializer : TolerantEnumSerializer<MediaKind>(MediaKind.entries)

internal object ProblemCodeSerializer : TolerantEnumSerializer<ProblemCode>(ProblemCode.entries)

internal object ActivityStateSerializer : TolerantEnumSerializer<ActivityState>(ActivityState.entries)

internal object ActivityWaitingReasonSerializer : TolerantEnumSerializer<ActivityWaitingReason>(ActivityWaitingReason.entries)

internal object ActivityResultSerializer : TolerantEnumSerializer<ActivityResult>(ActivityResult.entries)
