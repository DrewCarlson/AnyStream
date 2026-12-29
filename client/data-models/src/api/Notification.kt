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
import anystream.models.UserListId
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

    /** A run's counters or state changed. Coalesced per run and always sent when a run settles. */
    @Serializable
    @SerialName("activity.run_changed")
    data class RunChanged(
        val run: OperationSummaryView,
    ) : Notification {
        override val scope: NotificationScope get() = NotificationScope.Global
    }

    /** A file's lifecycle state or open problems changed. */
    @Serializable
    @SerialName("activity.item_status_changed")
    data class ItemStatusChanged(
        val item: ItemSummaryView,
    ) : Notification {
        override val scope: NotificationScope get() = NotificationScope.Global
    }

    @Serializable
    @SerialName("activity.previews_changed")
    data class PreviewsChanged(
        val previews: List<PreviewActivityView>,
    ) : Notification {
        override val scope: NotificationScope get() = NotificationScope.Global
    }

    /**
     * Everything the server works on. Only sent to connections that ask for it with `activity=1`, as older clients
     * can't read it, and with what the user may see.
     */
    @Serializable
    @SerialName("activity.changed")
    data class ActivityChanged(
        val snapshot: ActivitySnapshot,
    ) : Notification {
        override val scope: NotificationScope get() = NotificationScope.Global
    }

    /**
     * A download was added, removed or got another state, but not when it only made progress. Only sent to connections
     * that ask for it with `acquisitions=1`, as older clients can't read it, and at most once per second.
     */
    @Serializable
    @SerialName("acquisitions.changed")
    data object AcquisitionsChanged : Notification {
        override val scope: NotificationScope get() = NotificationScope.Downloads
    }

    /**
     * Somebody changed a setting of the server, which one isn't told. Only sent to connections that ask for it with
     * `settings=1`, as older clients can't read it.
     */
    @Serializable
    @SerialName("settings.changed")
    data object SettingsChanged : Notification {
        override val scope: NotificationScope get() = NotificationScope.Global
    }

    /**
     * Something is different about the requests of the user. Only sent to connections that ask for it with `requests=1`, as older
     * clients can't read it, and at most once per second.
     */
    @Serializable
    @SerialName("requests.changed")
    data class RequestsChanged(
        val userId: UserId,
    ) : Notification {
        override val scope: NotificationScope get() = NotificationScope.User(userId)
    }

    /** The same for the requests of all users. */
    @Serializable
    @SerialName("requests.to_review_changed")
    data object RequestsToReviewChanged : Notification {
        override val scope: NotificationScope get() = NotificationScope.Downloads
    }

    /**
     * Something is different about the requests to join a household that the user got or made. Only sent to connections that ask
     * for it with `household=1`, as older clients can't read it.
     */
    @Serializable
    @SerialName("household.requests_changed")
    data class HouseholdRequestsChanged(
        val userId: UserId,
    ) : Notification {
        override val scope: NotificationScope get() = NotificationScope.User(userId)
    }

    /** Events were dropped for this connection; reload state over REST. */
    @Serializable
    @SerialName("resync_required")
    data object ResyncRequired : Notification {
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

    // ---- playlists ---------------------------------------------------------

    /**
     * A playlist that the user sees, or saw until now, was changed, shared or
     * deleted, by them or by somebody else.
     */
    @Serializable
    @SerialName("playlist.changed")
    data class PlaylistChanged(
        val userId: UserId,
        val playlistId: UserListId,
    ) : Notification {
        override val scope: NotificationScope get() = NotificationScope.User(userId)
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

    /** For everybody who manages downloads. */
    @Serializable
    @SerialName("downloads")
    data object Downloads : NotificationScope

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
