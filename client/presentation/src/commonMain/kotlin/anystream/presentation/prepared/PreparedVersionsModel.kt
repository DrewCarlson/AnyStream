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
package anystream.presentation.prepared

import androidx.compose.runtime.Immutable
import anystream.models.MetadataId
import anystream.models.PreparedVersionState
import anystream.models.VideoQuality
import anystream.models.api.PreparedVersionView
import anystream.models.api.PreparedVersionsResponse
import anystream.presentation.media.toSizeString

/** The versions of a title that are converted in advance. */
@Immutable
data class PreparedVersionsModel(
    /** The title, or a show and its seasons to choose from. */
    val targets: List<PreparedTarget>,
    val target: PreparedTarget,
    /** Null while they are loading. */
    val versions: List<PreparedVersionModel>? = null,
    /** How many aren't in [versions]. */
    val moreCount: Int = 0,
    /** What can be ordered. */
    val qualities: List<VideoQuality> = emptyList(),
    /** Why nothing is converted although something is queued. */
    val waitingFor: String? = null,
    /** Why there are no [versions]. */
    val failure: String? = null,
    /** The result of the last change. */
    val message: String? = null,
    val onSelectTarget: (PreparedTarget) -> Unit = {},
    val onOrder: (VideoQuality) -> Unit = {},
    val onRetry: (PreparedVersionModel) -> Unit = {},
    val onDelete: (PreparedVersionModel) -> Unit = {},
    val onDismiss: () -> Unit = {},
)

data class PreparedTarget(
    val id: MetadataId,
    val name: String,
)

data class PreparedVersionModel(
    val id: Int,
    /** Like "Show · S1 E2 · Pilot". */
    val name: String,
    /** Like "1080p · 8 Mbps". */
    val quality: String,
    val state: String,
    val problem: String?,
    val canRetry: Boolean,
    /** Deleting it only cancels what wasn't done yet. */
    val isQueued: Boolean,
)

fun PreparedVersionsResponse.toModels(): List<PreparedVersionModel> =
    versions.map { version ->
        PreparedVersionModel(
            id = version.id,
            name = listOfNotNull(version.showTitle, version.episodeLabel, version.title).joinToString(" · "),
            quality = version.quality.label,
            state = describeState(version),
            problem = version.problem,
            canRetry = version.state == PreparedVersionState.FAILED,
            isQueued = version.state == PreparedVersionState.QUEUED,
        )
    }

private val PreparedVersionView.episodeLabel: String?
    get() = if (season != null && episode != null) "S$season E$episode" else null

private fun PreparedVersionsResponse.describeState(version: PreparedVersionView): String =
    when (version.state) {
        PreparedVersionState.QUEUED -> {
            val progress = current?.takeIf { it.id == version.id }?.progress
            when {
                progress == null -> "Queued"
                waitingFor != null -> "Paused at ${(progress * 100).toInt()}%"
                else -> "Transcoding, ${(progress * 100).toInt()}%"
            }
        }

        PreparedVersionState.READY -> {
            listOfNotNull("Ready", version.sizeBytes?.toSizeString()).joinToString(" · ")
        }

        PreparedVersionState.FAILED -> {
            "Failed"
        }

        PreparedVersionState.UNNEEDED -> {
            "Not needed, the original plays on every device"
        }

        null -> {
            "Unknown"
        }
    }
