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
package anystream.client.api

import anystream.models.ClientCapabilities
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.SubtitleCues
import anystream.models.SubtitleTrack
import anystream.models.TrackChoice
import anystream.models.UserId
import anystream.models.VideoQuality
import anystream.models.api.DownloadCheck
import anystream.models.api.DownloadChecksRequest
import anystream.models.api.DownloadConversion
import anystream.models.api.DownloadExtras
import anystream.models.api.DownloadInfo
import anystream.models.api.DownloadInfoRequest
import anystream.models.api.DownloadTracksRequest
import anystream.models.api.NextDownloads
import anystream.models.api.PlaybackProgress
import anystream.models.api.PlaybackProgressRequest
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.prepareGet
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlin.time.Clock

/** All requests name the owner of the downloads, so that nothing is mixed when another user signs in meanwhile. */
class DownloadsApiClient(
    private val core: AnyStreamApiCore,
) {
    /** @param order see [DownloadInfoRequest.order]. */
    suspend fun getInfo(
        userId: UserId,
        mediaLinkId: MediaLinkId,
        capabilities: ClientCapabilities,
        quality: VideoQuality?,
        order: String,
    ): DownloadInfo =
        core.http
            .post("/api/downloads/$mediaLinkId") {
                contentType(ContentType.Application.Json)
                setBody(DownloadInfoRequest(userId, capabilities, quality, order))
            }.bodyOrThrow()

    /** @return null when the server doesn't know the order anymore. */
    suspend fun getOrder(
        mediaLinkId: MediaLinkId,
        order: String,
    ): DownloadConversion? {
        val response = core.http.get("/api/downloads/$mediaLinkId/orders/$order")
        return if (response.status == HttpStatusCode.NotFound) null else response.bodyOrThrow()
    }

    /** The server doesn't need to keep the converted file any longer. */
    suspend fun deleteOrder(
        mediaLinkId: MediaLinkId,
        order: String,
    ) {
        val response = core.http.delete("/api/downloads/$mediaLinkId/orders/$order")
        if (response.status != HttpStatusCode.NotFound) response.orThrow()
    }

    /** @return null when the user can't see the show. */
    suspend fun getNext(
        userId: UserId,
        showId: MetadataId,
        count: Int,
    ): NextDownloads? {
        val response = core.http.get("/api/downloads/shows/$showId") {
            parameter("user", userId.value)
            parameter("count", count)
        }
        return if (response.status == HttpStatusCode.NotFound) null else response.bodyOrThrow()
    }

    suspend fun check(
        userId: UserId,
        mediaLinkIds: List<MediaLinkId>,
    ): List<DownloadCheck> =
        core.http
            .post("/api/downloads/check") {
                contentType(ContentType.Application.Json)
                setBody(DownloadChecksRequest(userId, mediaLinkIds))
            }.bodyOrThrow()

    /** @return null while the server still reads the file. */
    suspend fun getSubtitles(track: SubtitleTrack): SubtitleCues? {
        val response = core.http.get(checkNotNull(track.url))
        return if (response.status == HttpStatusCode.Accepted) null else response.bodyOrThrow()
    }

    /** What a player uses besides the file, as the server knows it now. */
    suspend fun getExtras(mediaLinkId: MediaLinkId): DownloadExtras = core.http.get("/api/downloads/$mediaLinkId/extras").bodyOrThrow()

    /** All pictures for seeking in one file. */
    suspend fun getPreviews(url: String): ByteArray {
        val response = core.http.get(url)
        response.orThrow()
        return response.readRawBytes()
    }

    /** Nothing happens when the server has another file by now, as its tracks can be others. */
    suspend fun rememberTracks(
        userId: UserId,
        mediaLinkId: MediaLinkId,
        version: String,
        tracks: TrackChoice,
    ) {
        val response = core.http.put("/api/downloads/$mediaLinkId/tracks") {
            contentType(ContentType.Application.Json)
            setBody(DownloadTracksRequest(userId, version, tracks))
        }
        if (response.status != HttpStatusCode.NotFound) response.orThrow()
    }

    suspend fun sendProgress(
        userId: UserId,
        entries: List<PlaybackProgress>,
        clock: Clock = Clock.System,
    ) {
        core.http
            .post("/api/stream/progress") {
                contentType(ContentType.Application.Json)
                setBody(PlaybackProgressRequest(userId, sentAt = clock.now(), entries))
            }.orThrow()
    }

    /** Whether the server has the file and could play it in another way. */
    suspend fun isReachable(info: DownloadInfo): Boolean =
        core.http
            .prepareGet(info.source.url) { header(HttpHeaders.Range, "bytes=0-0") }
            .execute { it.status.isSuccess() || it.status == HttpStatusCode.Conflict }
}
