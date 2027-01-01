/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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

import anystream.models.MetadataId
import kotlinx.serialization.Serializable
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Instant

const val PODCAST_URL_LENGTH_MAX = 2000

/** A podcast that the user has subscribed to. */
@Serializable
data class Podcast(
    /** Also of its cover. Neither podcasts nor episodes are part of a library. */
    val id: MetadataId,
    val title: String,
    val author: String? = null,
    /** Null when there is no cover. */
    val coverId: MetadataId? = null,
    /** Episodes since the user has subscribed that they haven't started. */
    val newCount: Int = 0,
)

@Serializable
data class PodcastEpisode(
    /** Episodes are opened and played like an [Audiobook] with this id. */
    val id: MetadataId,
    val title: String,
    val podcast: Podcast,
    /** The start of the description. */
    val summary: String? = null,
    val publishedAt: Instant,
    /** Zero when it isn't known. */
    val duration: Duration = ZERO,
    /** Null when the user hasn't started it. */
    val progress: AudiobookProgress? = null,
    val isNew: Boolean = false,
)

@Serializable
data class PodcastsResponse(
    /** From A to Z. */
    val podcasts: List<Podcast>,
    /** Of all podcasts, first what the user has started and then the newest. */
    val nextEpisodes: List<PodcastEpisode> = emptyList(),
)

@Serializable
data class PodcastResponse(
    val podcast: Podcast,
    val description: String? = null,
    /** The website of the podcast. */
    val siteUrl: String? = null,
    /** The newest is first. */
    val episodes: List<PodcastEpisode> = emptyList(),
    /** The server couldn't read the feed lately, so episodes can be missing. */
    val hasFailed: Boolean = false,
)

@Serializable
data class SubscribeToPodcastBody(
    /** Of the feed. */
    val url: String,
)

enum class PodcastProblem {
    INVALID_ADDRESS,
    UNREACHABLE,
    NO_PODCAST,
    NOT_ALLOWED,
    TOO_MANY,
}

/** Either the [podcast] or the [problem]. */
@Serializable
data class SubscribeToPodcastResponse(
    val podcast: Podcast? = null,
    val problem: PodcastProblem? = null,
)

@Serializable
data class ImportPodcastsResponse(
    /** How many podcasts are new for the user. */
    val added: Int,
    /** How many other new ones were left out, as the user has too many podcasts. */
    val omitted: Int = 0,
)
