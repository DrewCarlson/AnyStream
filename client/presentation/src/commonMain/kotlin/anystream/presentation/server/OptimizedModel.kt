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

import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.PreparedVersionState
import anystream.models.VideoQuality
import anystream.presentation.prepared.PreparedVersionModel
import anystream.presentation.settings.things.ThingAction
import anystream.presentation.settings.things.ThingQuestion

/** All versions that are transcoded before somebody plays them. */
data class OptimizedModel(
    override val isForbidden: Boolean = false,
    /** Null until those of the [filter] are loaded. */
    val versions: List<PreparedVersionModel>? = null,
    /** Null for all. */
    val filter: PreparedVersionState? = null,
    val filters: List<OptimizedFilter> = emptyList(),
    /** Like "41 GB of 100 GB used", null until it is known. */
    val space: String? = null,
    /** Why nothing is transcoded although something waits. */
    val waitingFor: String? = null,
    val hasMore: Boolean = false,
    val isLoading: Boolean = false,
    val hasFailed: Boolean = false,
    /** Null without a library of movies or shows. */
    val order: OptimizeOrder? = null,
    /** Deletes everything of the chosen [filter], null for all and when there is nothing. */
    val deleteAll: ThingAction? = null,
    /** What has to be confirmed. */
    val question: ThingQuestion? = null,
    val isBusy: Boolean = false,
    /** Lead to the space and to the hours for them, null where they can't be changed. */
    val spaceLink: SettingLink? = null,
    val hoursLink: SettingLink? = null,
    val feedback: ServerFeedback = ServerFeedback(),
    val onFilterChanged: (PreparedVersionState?) -> Unit = {},
    val onShowMore: () -> Unit = {},
    /** Of one that failed. */
    val onTryAgain: (PreparedVersionModel) -> Unit = {},
    val onDelete: (PreparedVersionModel) -> Unit = {},
    val onSettingClicked: (SettingLink) -> Unit = {},
    val onRetry: () -> Unit = {},
) : OverviewPageModel {
    companion object {
        const val EMPTY = "No optimized versions"
        const val EMPTY_TEXT = "Optimize titles ahead of time, so they start faster and need less from your server."
        const val FAILED = "Couldn't load the optimized versions."
    }
}

data class OptimizedFilter(
    /** Null for all. */
    val state: PreparedVersionState?,
    val label: String,
    val count: Int,
)

/** Optimizes everything of a library that the user hasn't watched. */
data class OptimizeOrder(
    val libraries: List<Library>,
    /** The best is first. */
    val qualities: List<VideoQuality>,
    val libraryId: LibraryId,
    val quality: VideoQuality,
    val onLibraryChanged: (LibraryId) -> Unit = {},
    val onQualityChanged: (VideoQuality) -> Unit = {},
    val onOrder: () -> Unit = {},
) {
    companion object {
        const val TITLE = "Optimize unwatched titles"
        const val HELP = "Titles you add later aren't included."
        const val QUALITY_HELP = "Videos below this quality keep their resolution."
        const val RUN = "Optimize"
    }
}
