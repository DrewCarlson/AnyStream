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

import anystream.models.MetadataId
import anystream.models.PlaybackSessionId
import anystream.models.UserPublic
import anystream.models.api.ActivityFailure
import anystream.models.api.ActivitySnapshot
import anystream.models.api.ActivityTask
import anystream.models.api.ProblemReport
import anystream.presentation.rename.RenameBrowser
import kotlin.time.Duration
import kotlin.time.Instant

/** What the server does, needs and did. Everything that is null isn't loaded yet. */
data class ActivityModel(
    val snapshot: ActivitySnapshot? = null,
    /** Whether the server doesn't tell what it does yet. */
    val isServerOutdated: Boolean = false,
    val hasFailed: Boolean = false,
    /** The shows and folders with files that need a decision. */
    val attention: List<AttentionGroup>? = null,
    val rename: RenameBrowser? = null,
    val hasMoreAttention: Boolean = false,
    val hasAttentionFailed: Boolean = false,
    /** Finished work, the newest is first. */
    val recent: List<RecentActivity> = emptyList(),
    val hasMoreRecent: Boolean = false,
    val hasRecentFailed: Boolean = false,
    /** What the server does regularly, null for those who can't configure it. */
    val schedules: SchedulesModel? = null,
    override val isForbidden: Boolean = false,
    /** Whether the user can pause and resume background work. */
    val canPause: Boolean = false,
    /** What is chosen in a sheet, or null. */
    val titleFinder: TitleFinderModel? = null,
    /** The files whose episodes can be chosen, or null. */
    val episodeFiles: EpisodeFilesModel? = null,
    /** For one file, in front of the [episodeFiles]. */
    val episodePicker: EpisodePickerModel? = null,
    /** What is shown in a sheet, or null. */
    val failures: ActivityFailures? = null,
    /** Of the task that is shown in a sheet, see [onTaskShown]. */
    val taskItems: ActivityItemsModel? = null,
    /** What is shown in a sheet, or null. */
    val entryItems: ActivityEntryItems? = null,
    /** The task whose sheet is open at first. */
    val firstTaskId: String? = null,
    val feedback: ServerFeedback = ServerFeedback(),
    /** Null when none is shown any more. */
    val onTaskShown: (id: String?) -> Unit = {},
    val onCancel: (ActivityTask) -> Unit = {},
    val onTryNow: (ActivityTask) -> Unit = {},
    val onSettingClicked: (SettingLink) -> Unit = {},
    val onPause: (PauseLength) -> Unit = {},
    val onResume: () -> Unit = {},
    val onShowMoreAttention: () -> Unit = {},
    val onRetryAttention: () -> Unit = {},
    /** Also after the last ones couldn't be loaded. */
    val onShowMoreRecent: () -> Unit = {},
    val onRetry: () -> Unit = {},
) : OverviewPageModel

data class ProblemsModel(
    /** The newest is first. */
    val reports: List<ProblemReport>? = null,
    val showsClosed: Boolean = false,
    val hasMore: Boolean = false,
    val isLoading: Boolean = false,
    val hasFailed: Boolean = false,
    val feedback: ServerFeedback = ServerFeedback(),
    override val isForbidden: Boolean = false,
    val onShowsClosedChanged: (Boolean) -> Unit = {},
    val onLoadMore: () -> Unit = {},
    val onRetry: () -> Unit = {},
    /** Without an answer it keeps the one it has. */
    val onAnswer: (report: ProblemReport, answer: String?, isClosed: Boolean) -> Unit = { _, _, _ -> },
    /** Answers that weren't saved yet, by the id of their report. */
    val drafts: Map<Int, String> = emptyMap(),
    /** Null forgets it. */
    val onDraftChanged: (report: ProblemReport, text: String?) -> Unit = { _, _ -> },
) : OverviewPageModel

/** The shows and folders with files that need a decision, like in [ActivityModel]. */
data class FilesModel(
    /** Null until they are loaded. */
    val attention: List<AttentionGroup>? = null,
    val rename: RenameBrowser? = null,
    val hasMore: Boolean = false,
    val hasFailed: Boolean = false,
    /** Whether the server can't tell it yet. */
    val isServerOutdated: Boolean = false,
    override val isForbidden: Boolean = false,
    /** What is chosen in a sheet, or null. */
    val titleFinder: TitleFinderModel? = null,
    /** The files whose episodes can be chosen, or null. */
    val episodeFiles: EpisodeFilesModel? = null,
    /** For one file, in front of the [episodeFiles]. */
    val episodePicker: EpisodePickerModel? = null,
    val feedback: ServerFeedback = ServerFeedback(),
    val onShowMore: () -> Unit = {},
    val onRetry: () -> Unit = {},
) : OverviewPageModel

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
    /** Like "Choose episodes", null when the files aren't episodes. */
    val chooseEpisodesLabel: String? = null,
    /** Whether any of the files has a match to keep. */
    val canKeepMatch: Boolean = true,
    val onImprove: (() -> Unit)? = null,
    val onChooseTitle: () -> Unit = {},
    val onChooseEpisodes: () -> Unit = {},
    val onKeepMatch: () -> Unit = {},
    val onTryAgain: () -> Unit = {},
)

/** The files of a show that need attention, to choose the episodes of each. */
data class EpisodeFilesModel(
    val name: String,
    /** Null until they are loaded. */
    val files: List<EpisodeFile>? = null,
    val hasFailed: Boolean = false,
    val onRetry: () -> Unit = {},
    val onDismiss: () -> Unit = {},
) {
    data class EpisodeFile(
        val id: String,
        val fileName: String,
        /** Like "Match may be wrong · S2 E5 · The Trial". */
        val details: String,
        val isProcessing: Boolean = false,
        val onChoose: () -> Unit = {},
    )
}

data class RecentActivity(
    val id: Long,
    val title: String,
    /** What was done and when, like "12 added · 2 hours ago". */
    val details: String,
    /** Whether nothing of it worked. */
    val hasProblem: Boolean = false,
    /** Null when there are no files that could be tried again. */
    val onShowFailures: (() -> Unit)? = null,
    /** Null when the server doesn't know what it was about. */
    val onShowItems: (() -> Unit)? = null,
)

/** What some finished work was about. */
data class ActivityEntryItems(
    val title: String,
    val details: String,
    val items: ActivityItemsModel,
    /** See [RecentActivity.onShowFailures]. */
    val onShowFailures: (() -> Unit)? = null,
    val onDismiss: () -> Unit = {},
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
