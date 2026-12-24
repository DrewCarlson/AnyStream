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
package anystream.client.api

import anystream.models.MetadataId
import anystream.models.api.ImportPodcastsResponse
import anystream.models.api.PodcastResponse
import anystream.models.api.PodcastsResponse
import anystream.models.api.SubscribeToPodcastBody
import anystream.models.api.SubscribeToPodcastResponse
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType

/** Episodes are opened with [AudiobooksApiClient]. Older servers answer all of this with the web client. */
class PodcastsApiClient(
    private val core: AnyStreamApiCore,
) {
    suspend fun getAll(): PodcastsResponse = core.http.get("/api/podcasts").bodyOrThrow()

    suspend fun get(podcastId: MetadataId): PodcastResponse = core.http.get("/api/podcasts/${podcastId.value}").bodyOrThrow()

    /** @param url of the feed. */
    suspend fun subscribe(url: String): SubscribeToPodcastResponse =
        core.http
            .post("/api/podcasts") {
                contentType(ContentType.Application.Json)
                setBody(SubscribeToPodcastBody(url))
            }.bodyOrThrow()

    suspend fun unsubscribe(podcastId: MetadataId) {
        core.http.delete("/api/podcasts/${podcastId.value}").orThrow()
    }

    /** An OPML file that other apps for podcasts can read. */
    suspend fun export(): String = core.http.get("/api/podcasts/opml").bodyOrThrow()

    suspend fun import(opml: String): ImportPodcastsResponse =
        core.http
            .post("/api/podcasts/opml") {
                contentType(ContentType.Text.Xml)
                setBody(opml)
            }.bodyOrThrow()
}
