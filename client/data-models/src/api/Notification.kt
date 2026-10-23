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

import anystream.models.DirectoryId
import anystream.models.ImageType
import anystream.models.LibraryId
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Stage
import anystream.models.UserId
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Push payload from `/api/ws/notifications`. Every variant carries a
 * [scope] the server uses to gate delivery: Global → admin only, Library →
 * library access required, User → self only.
 */
@Serializable
sealed interface Notification {
    val scope: NotificationScope

    /** Authenticated connection snapshot; clients refresh REST state after a gap. */
    @Serializable
    @SerialName("session.ready")
    data class SessionReady(
        val userId: UserId,
        val processingMetadataIds: List<MetadataId>,
    ) : Notification {
        override val scope: NotificationScope get() = NotificationScope.User(userId)
    }

    @Serializable
    @SerialName("activity.item_changed")
    data class ItemChanged(
        val mediaLinkId: MediaLinkId,
    ) : Notification {
        override val scope: NotificationScope get() = NotificationScope.Global
    }

    // ---- activity ----------------------------------------------------------

    /**
     * Per-folder rollup of jobs touching a (library, directory). Replaces
     * the per-job event stream; the activity surface re-renders from this
     * snapshot.
     */
    @Serializable
    @SerialName("activity.folder")
    data class FolderActivity(
        val libraryId: LibraryId,
        val directoryId: DirectoryId,
        val totalJobs: Int,
        val pendingCount: Int,
        val runningCount: Int,
        val doneCount: Int,
        val failedCount: Int,
        val cancelledCount: Int,
        val perStageProgress: Map<Stage, StageProgressUpdate>,
        val dominantStage: Stage?,
        val active: Boolean,
        val lastActivityAt: Long,
        /** Total media-link rows under this folder. */
        val itemsCount: Int = 0,
        /** Items that scanned but didn't match a metadata candidate. */
        val unmatchedCount: Int = 0,
        /** Items in FAILED state — the "broken" verb-bucket. */
        val brokenCount: Int = 0,
        /** `completed_at` of the most recent terminal SCAN root, if any. */
        val lastScanCompletedAt: Long? = null,
    ) : Notification {
        override val scope: NotificationScope get() = NotificationScope.Global
    }

    /**
     * A new top-level operation (any kind: scan, refresh-meta, refetch-images,
     * etc.) has begun. Replaces the previous scan-specific event.
     */
    @Serializable
    @SerialName("activity.operation_started")
    data class OperationStarted(
        val libraryId: LibraryId,
        val directoryId: DirectoryId,
        val rootJobId: Long,
        val kind: OperationKindView,
        val trigger: TriggerView,
        val startedAt: Long,
    ) : Notification {
        override val scope: NotificationScope get() = NotificationScope.Global
    }

    /** A top-level operation reached a terminal state (completed/failed/cancelled). */
    @Serializable
    @SerialName("activity.operation_completed")
    data class OperationCompleted(
        val libraryId: LibraryId,
        val directoryId: DirectoryId,
        val rootJobId: Long,
        val kind: OperationKindView,
        val trigger: TriggerView,
        val completedAt: Long,
        val itemsAdded: Int,
        val itemsFailed: Int,
        val itemsSkipped: Int,
    ) : Notification {
        override val scope: NotificationScope get() = NotificationScope.Global
    }

    // ---- media -------------------------------------------------------------

    /**
     * Coarse "the library list is stale" pulse. Admin clients refetch the
     * relevant grid; non-admin clients don't subscribe to this scope.
     */
    @Serializable
    @SerialName("media.changed")
    data class MediaChanged(
        val libraryId: LibraryId,
        val addedCount: Int = 0,
        val removedCount: Int = 0,
    ) : Notification {
        override val scope: NotificationScope get() = NotificationScope.Global
    }

    /**
     * A metadata item entered the processing window (refresh + image fetch
     * jobs running). Drives "card busy" UI cues. Admin-only.
     */
    @Serializable
    @SerialName("media.processing_started")
    data class MediaProcessingStarted(
        val metadataId: MetadataId,
    ) : Notification {
        override val scope: NotificationScope get() = NotificationScope.Global
    }

    /**
     * A metadata item left the processing window (no in-flight jobs remain).
     * Admin-only.
     */
    @Serializable
    @SerialName("media.processing_ended")
    data class MediaProcessingEnded(
        val metadataId: MetadataId,
    ) : Notification {
        override val scope: NotificationScope get() = NotificationScope.Global
    }

    /**
     * A new image was persisted for [metadataId]. Drives client cache-bust
     * via [version] (millis timestamp). Admin-only.
     */
    @Serializable
    @SerialName("media.image_changed")
    data class MediaImageChanged(
        val metadataId: MetadataId,
        val imageType: ImageType,
        val version: Long,
    ) : Notification {
        override val scope: NotificationScope get() = NotificationScope.Global
    }

    // ---- server ------------------------------------------------------------

    @Serializable
    @SerialName("server.stats")
    data class ServerStatsUpdate(
        val stats: ServerStats,
    ) : Notification {
        override val scope: NotificationScope get() = NotificationScope.Global
    }

    @Serializable
    @SerialName("server.log")
    data class ServerLog(
        val level: String,
        val timestamp: Long,
        val message: String,
        val markers: List<String> = emptyList(),
    ) : Notification {
        override val scope: NotificationScope get() = NotificationScope.Global
    }

    // ---- playback ----------------------------------------------------------

    /**
     * Snapshot of every active playback session. Debounced and pushed on
     * change (started / ended / position update past a threshold). Admin
     * only — drives the active-streams list on the settings screen.
     */
    @Serializable
    @SerialName("playback.sessions")
    data class PlaybackSessionsUpdate(
        val sessions: PlaybackSessions,
    ) : Notification {
        override val scope: NotificationScope get() = NotificationScope.Global
    }
}

/**
 * Per-stage progress payload carried on the wire for the admin activity
 * folder card. Mirrors [StageProgressView] but kept separate so the
 * notifications wire surface can evolve independently of the per-scan
 * summary view.
 */
@Serializable
data class StageProgressUpdate(
    val total: Int,
    val done: Int,
    val running: Int,
)

/**
 * Wire mirror of the server's `OperationKind`. Drives the History view's
 * icon + label for each operation row.
 */
@Serializable
enum class OperationKindView {
    SCAN,
    REFRESH_METADATA,
    REFETCH_IMAGES,
    IDENTIFY,
    OTHER,
}

/** Wire mirror of the server's `JobTrigger`. */
@Serializable
enum class TriggerView { MANUAL, AUTO }

/** Permission gate for [Notification] delivery, evaluated server-side. */
@Serializable
sealed interface NotificationScope {
    /** Admin-only. Default for anything that isn't user-addressed. */
    @Serializable
    @SerialName("global")
    data object Global : NotificationScope

    /** Requires read access to the named library (or admin). */
    @Serializable
    @SerialName("library")
    data class Library(
        val libraryId: LibraryId,
    ) : NotificationScope

    /** Self-only — addressed to a specific [UserId]. */
    @Serializable
    @SerialName("user")
    data class User(
        val userId: UserId,
    ) : NotificationScope
}

/**
 * Wire frame: the route flushes a 100ms-window batch instead of a frame per
 * event. Single events use a one-element list.
 */
@Serializable
data class NotificationBatch(
    val notifications: List<Notification>,
)
