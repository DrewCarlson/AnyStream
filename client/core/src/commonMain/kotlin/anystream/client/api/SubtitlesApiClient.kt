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
package anystream.client.api

import anystream.models.MediaLinkId
import anystream.models.api.OnlineSubtitle
import anystream.models.api.SubtitleDownloadRequest
import anystream.models.api.SubtitleDownloadResponse
import anystream.models.api.SubtitleDownloads
import anystream.models.api.SubtitleSearchResponse
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType

/** Finds subtitles for a video at an online provider, for users who can manage libraries. */
class SubtitlesApiClient(
    private val core: AnyStreamApiCore,
) {
    suspend fun getDownloads(mediaLinkId: MediaLinkId): SubtitleDownloads = core.http.get(mediaLinkId.path()).bodyOrThrow()

    suspend fun search(
        mediaLinkId: MediaLinkId,
        language: String,
    ): SubtitleSearchResponse =
        core.http
            .get("${mediaLinkId.path()}/search") { parameter("language", language) }
            .bodyOrThrow()

    /** @param token of the playback session that will show it, see [PlaybackSessionHandle.token]. */
    suspend fun download(
        mediaLinkId: MediaLinkId,
        subtitle: OnlineSubtitle,
        token: String?,
    ): SubtitleDownloadResponse {
        val response = core.http
            .post(mediaLinkId.path()) {
                contentType(ContentType.Application.Json)
                setBody(SubtitleDownloadRequest(subtitle, token))
            }.bodyOrThrow<SubtitleDownloadResponse>()
        return response.copy(track = response.track?.run { copy(url = url?.let(core::absoluteUrl)) })
    }

    suspend fun delete(
        mediaLinkId: MediaLinkId,
        id: String,
    ) {
        core.http.delete("${mediaLinkId.path()}/$id").orThrow()
    }

    private fun MediaLinkId.path() = "/api/subtitles/$value"
}
