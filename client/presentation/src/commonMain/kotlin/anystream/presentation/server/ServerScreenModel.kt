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
import anystream.models.PlaybackSessionId
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.HardwareStatus
import anystream.models.api.ProblemReport
import anystream.models.api.ServerTask
import anystream.presentation.core.ScreenModel
import anystream.routing.ServerPage

/** What administrators do with the server. Everything that is null isn't loaded yet. */
sealed interface ServerScreenModel : ScreenModel {
    val feedback: ServerFeedback

    data class Overview(
        /** Null without the permission to see it. */
        val playing: PlayingModel?,
        val pages: List<ServerPage>,
        val openProblemCount: Int = 0,
        override val feedback: ServerFeedback = ServerFeedback(),
        val onPageClicked: (ServerPage) -> Unit = {},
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
}

/** How the last action went. */
data class ServerFeedback(
    val message: String? = null,
    val onShown: () -> Unit = {},
)

data class PlayingModel(
    val sessions: List<PlayingSession>? = null,
    val hasFailed: Boolean = false,
    val onStop: (PlayingSession) -> Unit = {},
    val onRetry: () -> Unit = {},
)

data class PlayingSession(
    val id: PlaybackSessionId,
    val user: UserPublic?,
    val title: String,
    /** The user, and the episode. */
    val details: String,
    /** How it reaches the player. */
    val method: String?,
    val isConverted: Boolean,
    /** Null when the length isn't known. */
    val progress: Float? = null,
)

data class ServerLibrary(
    val id: LibraryId,
    val name: String,
    /** Null without the permission to see it. */
    val status: String? = null,
    val isScanning: Boolean = false,
    /** Files that nobody can find without help. */
    val problemCount: Int = 0,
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
