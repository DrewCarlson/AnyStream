/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
package anystream.presentation.server

import anystream.models.ContentAccess
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MetadataId
import anystream.models.PlaybackSessionId
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.ActivityFailure
import anystream.models.api.ActivitySnapshot
import anystream.models.api.ActivityTask
import anystream.models.api.HardwareStatus
import anystream.models.api.ProblemReport
import anystream.models.api.ServerTask
import anystream.models.api.SettingView
import anystream.presentation.core.ScreenModel
import anystream.routing.ServerPage
import kotlin.time.Duration
import kotlin.time.Instant

/** What administrators do with the server. Everything that is null isn't loaded yet. */
sealed interface ServerScreenModel : ScreenModel {
    val feedback: ServerFeedback

    data class Overview(
        /** Null without the permission to see it. */
        val playing: PlayingModel?,
        val pages: List<ServerPage>,
        /** What the server does, null when that isn't known. */
        val activity: ActivityCardModel? = null,
        val openProblemCount: Int = 0,
        override val feedback: ServerFeedback = ServerFeedback(),
        val onPageClicked: (ServerPage) -> Unit = {},
    ) : ServerScreenModel

    data class Activity(
        val snapshot: ActivitySnapshot? = null,
        /** Whether the server doesn't tell what it does yet. */
        val isServerOutdated: Boolean = false,
        val hasFailed: Boolean = false,
        /** The shows and folders with files that need a decision. */
        val attention: List<AttentionGroup>? = null,
        val hasMoreAttention: Boolean = false,
        val hasAttentionFailed: Boolean = false,
        /** Finished work, the newest is first. */
        val recent: List<RecentActivity> = emptyList(),
        val hasMoreRecent: Boolean = false,
        val hasRecentFailed: Boolean = false,
        /** Whether the user can pause and resume background work. */
        val canPause: Boolean = false,
        /** What is chosen in a sheet, or null. */
        val titleFinder: TitleFinderModel? = null,
        /** What is shown in a sheet, or null. */
        val failures: ActivityFailures? = null,
        override val feedback: ServerFeedback = ServerFeedback(),
        val onCancel: (ActivityTask) -> Unit = {},
        val onTryNow: (ActivityTask) -> Unit = {},
        val onPause: (PauseLength) -> Unit = {},
        val onResume: () -> Unit = {},
        val onShowMoreAttention: () -> Unit = {},
        val onRetryAttention: () -> Unit = {},
        /** Also after the last ones couldn't be loaded. */
        val onShowMoreRecent: () -> Unit = {},
        val onRetry: () -> Unit = {},
    ) : ServerScreenModel

    data class Conversion(
        /** Only what is converted. */
        val playing: PlayingModel,
        val hardware: HardwareStatus? = null,
        val hasFailed: Boolean = false,
        override val feedback: ServerFeedback = ServerFeedback(),
        val onCheckAgain: () -> Unit = {},
        val onRetry: () -> Unit = {},
    ) : ServerScreenModel

    data class Libraries(
        val libraries: List<ServerLibrary>? = null,
        /** The newest is first, null without the permission to see them. */
        val scans: List<RecentScan>? = null,
        val hasFailed: Boolean = false,
        override val feedback: ServerFeedback = ServerFeedback(),
        val onScan: (LibraryId) -> Unit = {},
        val onRetry: () -> Unit = {},
    ) : ServerScreenModel

    data class Storage(
        val summary: StorageSummary? = null,
        val hasFailed: Boolean = false,
        val list: StorageListModel = StorageListModel(),
        /** What the user has to confirm, or null. */
        val removal: StorageRemoval? = null,
        val isBusy: Boolean = false,
        override val feedback: ServerFeedback = ServerFeedback(),
        val onDeleteServerFiles: (ServerFilesKind) -> Unit = {},
        val onRetry: () -> Unit = {},
    ) : ServerScreenModel

    data class Problems(
        /** The newest is first. */
        val reports: List<ProblemReport>? = null,
        val showsClosed: Boolean = false,
        val hasMore: Boolean = false,
        val isLoading: Boolean = false,
        val hasFailed: Boolean = false,
        override val feedback: ServerFeedback = ServerFeedback(),
        val onShowsClosedChanged: (Boolean) -> Unit = {},
        val onLoadMore: () -> Unit = {},
        val onRetry: () -> Unit = {},
        /** Without an answer it keeps the one it has. */
        val onAnswer: (report: ProblemReport, answer: String?, isClosed: Boolean) -> Unit = { _, _, _ -> },
    ) : ServerScreenModel

    data class Tasks(
        val tasks: List<ServerTask>? = null,
        val hasFailed: Boolean = false,
        override val feedback: ServerFeedback = ServerFeedback(),
        val onStart: (ServerTask) -> Unit = {},
        val onRetry: () -> Unit = {},
    ) : ServerScreenModel

    data class Users(
        val users: List<ServerUser>? = null,
        val invites: List<ServerInvite> = emptyList(),
        /** What an invited user can be limited to. */
        val libraries: List<Library> = emptyList(),
        val hasFailed: Boolean = false,
        val isBusy: Boolean = false,
        override val feedback: ServerFeedback = ServerFeedback(),
        val onCreateInvite: (ContentAccess) -> Unit = {},
        val onDeleteInvite: (ServerInvite) -> Unit = {},
        val onRetry: () -> Unit = {},
    ) : ServerScreenModel

    data class Settings(
        val settings: List<SettingView>? = null,
        val hasFailed: Boolean = false,
        val isBusy: Boolean = false,
        /** What is entered in a dialog, or null. */
        val edit: SettingEdit? = null,
        override val feedback: ServerFeedback = ServerFeedback(),
        val onChange: (setting: SettingView, text: String) -> Unit = { _, _ -> },
        val onEdit: (SettingView) -> Unit = {},
        val onRetry: () -> Unit = {},
    ) : ServerScreenModel
}

enum class AttentionAction { CHOOSE_TITLE, REVIEW_MATCH, TRY_AGAIN }

/** A show or folder with files that need a decision, with the one [action] that helps most of them. */
data class AttentionGroup(
    val id: String,
    val name: String,
    val details: List<String>,
    /** Null when nothing can be done here, or it is done already. */
    val action: AttentionAction? = null,
    val actionLabel: String = "",
    /** What the files were matched with, like "Dune (2021)". */
    val matchedTitle: String? = null,
    /** Like "Choose another movie", null when there is nothing to choose from. */
    val chooseOtherLabel: String? = null,
    val onChooseTitle: () -> Unit = {},
    val onKeepMatch: () -> Unit = {},
    val onTryAgain: () -> Unit = {},
)

data class RecentActivity(
    val id: Long,
    val title: String,
    /** What was done and when, like "12 added · 2 hours ago". */
    val details: String,
    /** Whether nothing of it worked. */
    val hasProblem: Boolean = false,
    /** Null when there are no files that could be tried again. */
    val onShowFailures: (() -> Unit)? = null,
)

/** Files of which something couldn't be prepared. */
data class ActivityFailures(
    val title: String,
    val details: String,
    val files: List<ActivityFailure>? = null,
    val hasFailed: Boolean = false,
    val onRetryLoading: () -> Unit = {},
    val onTryAgain: () -> Unit = {},
    val onDismiss: () -> Unit = {},
)

data class SettingEdit(
    val setting: SettingView,
    /** Why the last value wasn't saved. */
    val error: String? = null,
    val onSave: (text: String) -> Unit = {},
    /** Null when it has the default. */
    val onReset: (() -> Unit)? = null,
    val onDismiss: () -> Unit = {},
)

/** How the last action went. */
data class ServerFeedback(
    val message: String? = null,
    val onShown: () -> Unit = {},
    val isError: Boolean = false,
)

data class PlayingModel(
    /** All streams, see [toCards]. */
    val sessions: List<PlayingSession>? = null,
    val hasFailed: Boolean = false,
    val onOpen: (PlaybackSessionId) -> Unit = {},
    val onRetry: () -> Unit = {},
)

data class PlayingSession(
    val id: PlaybackSessionId,
    val user: UserPublic?,
    val title: String,
    /** The episode, year or artist. */
    val subtitle: String? = null,
    /** With the number of the episode in words. */
    val spokenTitle: String = title,
    val metadataId: MetadataId? = null,
    /** How it reaches the player, like "Transcoding". */
    val method: String? = null,
    val isConverted: Boolean = false,
    /** What stands next to the [method]: why it is transcoded, or otherwise the picture or sound. */
    val quality: String? = null,
    /** Why the original file isn't played, in a few words and in whole sentences. */
    val reasonTitle: String? = null,
    val reason: String? = null,
    /** Whether the original needs more than the bandwidth limit. */
    val isOverLimit: Boolean = false,
    /** What the player told last, see [rememberPosition]. */
    val position: Duration = Duration.ZERO,
    /** Null when the length isn't known. */
    val runtime: Duration? = null,
    /** False when the player doesn't tell, like [isBuffering]. */
    val isPaused: Boolean = false,
    val isBuffering: Boolean = false,
    val device: String? = null,
    val app: String? = null,
    /** Null when it isn't known. */
    val isRemote: Boolean? = null,
    val startedAt: Instant? = null,
    /** In bits per second. */
    val bandwidth: Long? = null,
    /** Like "Hardware (NVENC)", null when the video isn't transcoded. */
    val transcoder: String? = null,
    /** What the hardware does. */
    val transcoderSteps: String? = null,
    val details: List<PlayingDetail> = emptyList(),
    /** Everyone who watches together, with [user] first. Empty when it is only one. */
    val group: List<UserPublic> = emptyList(),
    /** Whether it can be paused and gets messages. */
    val canControl: Boolean = false,
    val replaces: PlaybackSessionId? = null,
    /** The best comes first. */
    val artworkUrls: List<String> = emptyList(),
    /** Whether the artwork is square. */
    val isCover: Boolean = false,
)

/** What the file contains and what is sent. Null is unknown or missing. */
data class PlayingDetail(
    val label: String,
    val original: String?,
    val sent: String?,
)

data class ServerLibrary(
    val id: LibraryId,
    val name: String,
    /** Null without the permission to see it. */
    val status: String? = null,
    val isScanning: Boolean = false,
    /** Files that nobody can find without help. */
    val problemCount: Int = 0,
    /** Says which files were left out because their type isn't supported. */
    val skippedFiles: String? = null,
)

data class RecentScan(
    val id: Long,
    val title: String,
    val result: String,
    val problem: String? = null,
)

data class ServerUser(
    val id: UserId,
    val user: UserPublic,
    val details: String,
)

data class ServerInvite(
    /** Creates the account together with a name and a password. */
    val code: String,
    val url: String,
    val details: String,
)
