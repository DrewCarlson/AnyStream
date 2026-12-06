/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
import anystream.models.PlaybackMethod
import anystream.models.PlaybackMethodSerializer
import anystream.models.PlaybackReason
import anystream.models.PlaybackReasonsSerializer
import anystream.models.ProblemType
import anystream.models.ProblemTypeSerializer
import anystream.models.UserPublic
import kotlinx.serialization.Serializable
import kotlin.time.Duration
import kotlin.time.Instant

/** The longest description of a problem, and the longest answer. */
const val MAX_PROBLEM_TEXT_LENGTH = 1000

/** Needs a title or a file. The server knows the device and how the file is played. */
@Serializable
data class ProblemReportBody(
    @Serializable(ProblemTypeSerializer::class)
    val type: ProblemType? = null,
    /** Can be empty, except for [ProblemType.OTHER]. */
    val text: String = "",
    /** Null for the title of the file. */
    val metadataId: MetadataId? = null,
    val mediaLinkId: MediaLinkId? = null,
    /** Where the player is, null when the file isn't playing. */
    val position: Duration? = null,
)

/** A reported problem, with the names that the title had then. */
@Serializable
data class ProblemReport(
    val id: Int,
    /** Null when this version doesn't know the type. */
    @Serializable(ProblemTypeSerializer::class)
    val type: ProblemType? = null,
    val text: String = "",
    val title: String,
    /** Null for movies and shows. */
    val showTitle: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    /** Null when the library doesn't have the title anymore. */
    val metadataId: MetadataId? = null,
    val createdAt: Instant,
    val answer: String? = null,
    val isClosed: Boolean = false,
    /** Only for those who manage the libraries. */
    val details: ProblemDetails? = null,
)

/** What helps to find the cause. */
@Serializable
data class ProblemDetails(
    val user: UserPublic,
    val filePath: String? = null,
    val position: Duration? = null,
    /** Null when the file wasn't playing. */
    @Serializable(PlaybackMethodSerializer::class)
    val method: PlaybackMethod? = null,
    /** Why the file wasn't played as it is. */
    @Serializable(PlaybackReasonsSerializer::class)
    val reasons: Set<PlaybackReason> = emptySet(),
    val device: String? = null,
    val client: String? = null,
)

/** @property nextCursor for older reports, null when there are none. */
@Serializable
data class ProblemReportsResponse(
    /** The newest is first. */
    val reports: List<ProblemReport>,
    val nextCursor: String? = null,
)

@Serializable
data class ProblemReportsCount(
    val open: Int = 0,
)

@Serializable
data class ProblemAnswerBody(
    /** Null keeps the one that somebody else may have written meanwhile, an empty one removes it. */
    val answer: String? = null,
    val isClosed: Boolean = false,
)
