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
import anystream.models.MetadataId
import anystream.models.PreparedVersionState
import anystream.models.PreparedVersionStateSerializer
import anystream.models.VideoQuality
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable

/** A file that is converted before somebody plays it, so that the server doesn't have to do it while it is played. */
@Poko
@Serializable
class PreparedVersionView(
    val id: Int,
    /** The name of the file when it has no title. */
    val title: String,
    val showTitle: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val metadataId: MetadataId? = null,
    val quality: VideoQuality,
    /** Null when this version doesn't know the state. */
    @Serializable(PreparedVersionStateSerializer::class)
    val state: PreparedVersionState?,
    val sizeBytes: Long? = null,
    /** Why it failed. */
    val problem: String? = null,
)

/** The version that is converted at the moment. */
@Poko
@Serializable
class PreparedVersionProgress(
    val id: Int,
    /** From 0 to 1. */
    val progress: Float,
)

@Poko
@Serializable
class PreparedVersionsResponse(
    /** The requested page. */
    val versions: List<PreparedVersionView>,
    /** How many there are on all pages. */
    val total: Int,
    /** How many there are of each state, by its name, no matter which are requested. */
    val counts: Map<String, Int>,
    val current: PreparedVersionProgress? = null,
    /** Why nothing is converted although versions are queued. */
    val waitingFor: String? = null,
    val usedBytes: Long,
    /** Null without a limit. */
    val maxBytes: Long? = null,
    /** What can be ordered, the best first. */
    val qualities: List<VideoQuality>,
)

/** Orders a version of a movie, an episode or all episodes of a season or show, or of everything unwatched of a library. */
@Poko
@Serializable
class PrepareVersionsBody(
    val quality: VideoQuality,
    val metadataId: MetadataId? = null,
    val libraryId: LibraryId? = null,
)

@Poko
@Serializable
class PrepareVersionsResponse(
    /** How many were added to the queue, those that exist already don't count. */
    val added: Int,
)
