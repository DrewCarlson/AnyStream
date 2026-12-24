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
package anystream.db

import anystream.models.MetadataId
import kotlinx.serialization.Serializable
import kotlin.time.Duration
import kotlin.time.Instant

/** What a feed says about a podcast. */
data class PodcastFeed(
    val title: String,
    val author: String? = null,
    val description: String? = null,
    val siteUrl: String? = null,
    val imageUrl: String? = null,
    val isExplicit: Boolean = false,
    val episodes: List<PodcastFeedEpisode> = emptyList(),
)

data class PodcastFeedEpisode(
    /** What the episode is recognized by. */
    val guid: String,
    val title: String,
    val audioUrl: String,
    val mimeType: String,
    /** Not all feeds tell it, the episode is new then when it is found. */
    val publishedAt: Instant? = null,
    val description: String? = null,
    val sizeBytes: Long? = null,
    val duration: Duration? = null,
    val isExplicit: Boolean = false,
    val chapters: List<PodcastChapter> = emptyList(),
    /** Where the chapters are when the feed doesn't have them itself. */
    val chaptersUrl: String? = null,
)

@Serializable
data class PodcastChapter(
    val title: String?,
    val startMs: Long,
)

/** A feed that has to be read. */
class PodcastSource(
    val id: MetadataId,
    val url: String,
    val etag: String?,
    val lastModified: String?,
    val checkedAt: Instant?,
    val failures: Int,
)

/** Where the audio of an episode is. */
class PodcastAudio(
    val url: String,
    val mimeType: String,
    val duration: Duration,
    val position: Duration,
)
