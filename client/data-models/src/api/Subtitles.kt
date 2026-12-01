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

import anystream.models.SubtitleTrack
import kotlinx.serialization.Serializable
import kotlin.time.Instant

/** A subtitle that an online provider has for a video. */
@Serializable
data class OnlineSubtitle(
    val provider: String,
    /** Only known to the [provider]. */
    val fileId: String,
    /** An ISO 639-2/T code. */
    val language: String,
    /** The version of the video that it was made for, often the name of a file. */
    val release: String? = null,
    /** Made for exactly the same file, so its timing is right. */
    val isExactMatch: Boolean = false,
    val isForced: Boolean = false,
    val isHearingImpaired: Boolean = false,
    /** Not translated by a person. */
    val isMachineTranslated: Boolean = false,
    val downloads: Int = 0,
)

/** What users should know about a subtitle before they choose it. */
val OnlineSubtitle.details: String
    get() = listOfNotNull(
        "Exact match".takeIf { isExactMatch },
        "Forced".takeIf { isForced },
        "SDH".takeIf { isHearingImpaired },
        "Machine translated".takeIf { isMachineTranslated },
        if (downloads == 1) "1 download" else "$downloads downloads",
    ).joinToString(" · ")

/** A subtitle that the server has stored for a video. */
@Serializable
data class DownloadedSubtitle(
    val id: String,
    val provider: String,
    val fileId: String,
    val language: String,
    val title: String? = null,
    val isForced: Boolean = false,
    val isHearingImpaired: Boolean = false,
    val createdAt: Instant,
)

/** The subtitles that were downloaded for a video, and what is needed to find more. */
@Serializable
data class SubtitleDownloads(
    /** What an administrator has to do before subtitles can be found, null when nothing is missing. */
    val problem: String? = null,
    /** The one to look for first. */
    val language: String,
    val subtitles: List<DownloadedSubtitle> = emptyList(),
)

@Serializable
data class SubtitleSearchResponse(
    /** The best one comes first. */
    val subtitles: List<OnlineSubtitle> = emptyList(),
    /** Why nothing could be searched, in words for the user. */
    val problem: String? = null,
)

@Serializable
data class SubtitleDownloadRequest(
    val subtitle: OnlineSubtitle,
    /** Of the player that wants to show it, null when nothing is playing. */
    val token: String? = null,
)

@Serializable
data class SubtitleDownloadResponse(
    /** Can be chosen in every player of the file, with a url for the one that asked. */
    val track: SubtitleTrack? = null,
    /** Why it couldn't be downloaded, in words for the user. */
    val problem: String? = null,
)
