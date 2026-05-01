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

import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Stage
import kotlinx.serialization.Serializable

/**
 * Cross-boundary projection of the server's `ActivityEvent` sealed type. The
 * server-side variants carry types that aren't `@Serializable` (e.g. the
 * `Throwable` inside `WorkerOutcome.Failure`); this hierarchy carries only
 * primitives so a websocket client can deserialize cleanly without dragging
 * in `library-manager`.
 */
@Serializable
sealed interface ActivityEventView {
    @Serializable
    sealed interface Lifecycle : ActivityEventView {
        val mediaLinkId: MediaLinkId

        @Serializable
        data class Discovered(
            override val mediaLinkId: MediaLinkId,
        ) : Lifecycle

        @Serializable
        data class Identified(
            override val mediaLinkId: MediaLinkId,
            val metadataId: MetadataId,
        ) : Lifecycle

        @Serializable
        data class Analyzed(
            override val mediaLinkId: MediaLinkId,
        ) : Lifecycle

        @Serializable
        data class Enriched(
            override val mediaLinkId: MediaLinkId,
        ) : Lifecycle

        @Serializable
        data class Refreshed(
            override val mediaLinkId: MediaLinkId,
        ) : Lifecycle

        @Serializable
        data class IdentifyFailed(
            override val mediaLinkId: MediaLinkId,
            val failureKind: String,
            val failureDetail: String?,
        ) : Lifecycle

        @Serializable
        data class FailedAtStage(
            override val mediaLinkId: MediaLinkId,
            val stage: Stage,
            val failureKind: String,
            val failureDetail: String?,
        ) : Lifecycle
    }

    @Serializable
    sealed interface JobQueue : ActivityEventView {
        val jobId: Long

        @Serializable
        data class Enqueued(
            override val jobId: Long,
            val stage: Stage,
        ) : JobQueue

        @Serializable
        data class Claimed(
            override val jobId: Long,
            val workerId: String,
        ) : JobQueue

        @Serializable
        data class Completed(
            override val jobId: Long,
        ) : JobQueue

        @Serializable
        data class Failed(
            override val jobId: Long,
            val error: String,
        ) : JobQueue

        @Serializable
        data class Cancelled(
            override val jobId: Long,
        ) : JobQueue
    }

    /**
     * A scan-level rollup change. Subscribers can update the sidebar progress
     * line and the Scans list directly from [summary] without re-fetching.
     */
    @Serializable
    data class ScanProgressUpdate(
        val summary: ScanSummaryView,
    ) : ActivityEventView

    /**
     * A scan reached a fully terminal state. Subscribers should drop the
     * scan from any "active" UI and refresh the historical Scans list.
     */
    @Serializable
    data class ScanCompleted(
        val rootJobId: Long,
        val summary: ScanSummaryView,
    ) : ActivityEventView

    /**
     * One Item changed. Subscribers can upsert by `summary.mediaLinkId`.
     */
    @Serializable
    data class ItemUpdated(
        val summary: ItemSummaryView,
    ) : ActivityEventView

    /**
     * One Task changed. Subscribers can upsert by `task.id`.
     */
    @Serializable
    data class TaskUpdated(
        val task: JobView,
    ) : ActivityEventView
}
