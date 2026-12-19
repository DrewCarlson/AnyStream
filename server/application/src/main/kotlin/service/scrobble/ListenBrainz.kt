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
package anystream.service.scrobble

import anystream.db.QueuedScrobble
import anystream.db.ScrobbleTitle
import anystream.di.ServerScope
import anystream.models.api.ScrobbleService.LISTENBRAINZ
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.client.request.header
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import io.ktor.http.isSuccess
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

private const val API = "https://api.listenbrainz.org/1"

/** See https://listenbrainz.readthedocs.io/en/latest/users/api/core.html. The credentials are the token of the user. */
@SingleIn(ServerScope::class)
@Inject
class ListenBrainz(
    private val http: ScrobbleHttp,
) : ScrobbleClient {
    override suspend fun isAvailable(): Boolean = true

    /** @return null when the token is wrong. */
    internal suspend fun connect(token: String): ConnectedAccount? {
        val answer = http.request(LISTENBRAINZ) {
            url("$API/validate-token")
            header(HttpHeaders.Authorization, "Token $token")
        }
        if (answer.status.value in 400..401) return null
        if (!answer.status.isSuccess()) throw unavailable(LISTENBRAINZ)
        val name = answer.decode<TokenAnswer>(LISTENBRAINZ).takeIf { it.isValid }?.userName ?: return null
        return ConnectedAccount(name, token)
    }

    override suspend fun send(
        credentials: String,
        scrobbles: List<QueuedScrobble>,
    ) {
        val listens = buildJsonObject {
            put("listen_type", if (scrobbles.size == 1) "single" else "import")
            putJsonArray("payload") {
                scrobbles.forEach { scrobble ->
                    val track = scrobble.title as ScrobbleTitle.Track
                    addJsonObject {
                        put("listened_at", scrobble.playedAt.epochSeconds)
                        putJsonObject("track_metadata") {
                            put("artist_name", track.artist)
                            put("track_name", track.title)
                            if (track.album.isNotEmpty()) put("release_name", track.album)
                            putJsonObject("additional_info") {
                                put("media_player", "AnyStream")
                                put("submission_client", "AnyStream")
                                track.number?.let { put("tracknumber", it) }
                                track.duration?.let { put("duration_ms", it.inWholeMilliseconds) }
                            }
                        }
                    }
                }
            }
        }
        val answer = http.request(LISTENBRAINZ) {
            method = HttpMethod.Post
            url("$API/submit-listens")
            header(HttpHeaders.Authorization, "Token $credentials")
            setBody(TextContent(listens.toString(), ContentType.Application.Json))
        }
        when {
            answer.status.isSuccess() -> return
            answer.status.value == 401 -> throw loginRejected(LISTENBRAINZ)
            answer.status.value == 400 -> throw titlesRejected(LISTENBRAINZ)
            else -> throw unavailable(LISTENBRAINZ, answer.retryAfter)
        }
    }
}

@Serializable
private class TokenAnswer(
    @SerialName("valid")
    val isValid: Boolean = false,
    @SerialName("user_name")
    val userName: String? = null,
)
