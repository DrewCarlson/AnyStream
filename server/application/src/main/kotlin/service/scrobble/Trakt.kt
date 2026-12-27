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
import anystream.db.SettingsDao
import anystream.di.ServerScope
import anystream.models.api.ScrobbleService.TRAKT
import anystream.settings.ServerSettings
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import io.ktor.http.isSuccess
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

private const val API = "https://api.trakt.tv"
private const val REDIRECT_URI = "urn:ietf:wg:oauth:2.0:oob"

/** Tokens are valid for a day. */
private val REFRESH_BEFORE = 1.hours

/** See https://trakt.docs.apiary.io. The credentials are [TraktTokens] as JSON. */
@SingleIn(ServerScope::class)
@Inject
class Trakt(
    private val http: ScrobbleHttp,
    private val settings: SettingsDao,
) : PageLoginClient {
    private suspend fun findId() = settings.get(ServerSettings.TraktId)

    private suspend fun findSecret() = settings.get(ServerSettings.TraktSecret)

    override suspend fun isAvailable(): Boolean = findId().isNotEmpty() && findSecret().isNotEmpty()

    override suspend fun startLogin(): PageLoginClient.Page {
        val code = requestCode(findId())
        return PageLoginClient.Page(code.url, code.userCode, code.deviceCode, code.interval.seconds)
    }

    private suspend fun requestCode(id: String): TraktDeviceCode {
        val answer = post("oauth/device/code", buildJsonObject { put("client_id", id) })
        if (answer.status.value in setOf(401, 403)) throw keyRejected(TRAKT)
        if (!answer.status.isSuccess()) throw unavailable(TRAKT)
        return answer.decode<TraktDeviceCode>(TRAKT)
    }

    /** Why this client [id] can't be used, null when it can. */
    suspend fun findProblem(id: String): String? =
        try {
            requestCode(id)
            null
        } catch (e: ScrobbleException) {
            if (e.isKeyRejected) "Trakt rejected the client ID." else "Couldn't reach Trakt. Try again later."
        }

    override suspend fun finishLogin(secret: String): ConnectedAccount? {
        val id = findId()
        val clientSecret = findSecret()
        val answer = post(
            "oauth/device/token",
            buildJsonObject {
                put("code", secret)
                put("client_id", id)
                put("client_secret", clientSecret)
            },
        )
        when (answer.status.value) {
            200 -> Unit

            // The user hasn't decided yet, or the last question was too early.
            400, 429 -> return null

            401, 403 -> throw keyRejected(TRAKT)

            404, 409, 410, 418 -> throw loginRejected(TRAKT)

            else -> throw unavailable(TRAKT)
        }
        val tokens = answer.decode<TraktTokens>(TRAKT)
        val user = http.request(TRAKT) {
            url("$API/users/settings")
            authorize(id, tokens)
        }
        if (!user.status.isSuccess()) throw unavailable(TRAKT)
        return ConnectedAccount(user.decode<TraktSettings>(TRAKT).user.name, answerJson.encodeToString(tokens))
    }

    override suspend fun refresh(credentials: String): String? {
        val tokens = answerJson.decodeFromString<TraktTokens>(credentials)
        if (Clock.System.now().epochSeconds < tokens.createdAt + tokens.expiresIn - REFRESH_BEFORE.inWholeSeconds) return null
        val id = findId()
        val clientSecret = findSecret()
        val answer = post(
            "oauth/token",
            buildJsonObject {
                put("refresh_token", tokens.refreshToken)
                put("client_id", id)
                put("client_secret", clientSecret)
                put("redirect_uri", REDIRECT_URI)
                put("grant_type", "refresh_token")
            },
        )
        return when {
            answer.status.isSuccess() -> answerJson.encodeToString(answer.decode<TraktTokens>(TRAKT))
            answer.status.value in 400..401 -> throw loginRejected(TRAKT)
            else -> throw unavailable(TRAKT, answer.retryAfter)
        }
    }

    override suspend fun send(
        credentials: String,
        scrobbles: List<QueuedScrobble>,
    ) {
        val id = findId()
        val tokens = answerJson.decodeFromString<TraktTokens>(credentials)
        val answer = post("sync/history", createHistory(scrobbles), id, tokens)
        when {
            answer.status.isSuccess() -> return
            answer.status.value == 401 -> throw loginRejected(TRAKT)
            answer.status.value == 403 -> throw keyRejected(TRAKT)
            answer.status.value in setOf(400, 422) -> throw titlesRejected(TRAKT)
            else -> throw unavailable(TRAKT, answer.retryAfter)
        }
    }

    private suspend fun post(
        path: String,
        body: JsonElement,
        id: String? = null,
        tokens: TraktTokens? = null,
    ): ScrobbleAnswer =
        http.request(TRAKT) {
            method = HttpMethod.Post
            url("$API/$path")
            if (id != null && tokens != null) authorize(id, tokens)
            setBody(TextContent(body.toString(), ContentType.Application.Json))
        }

    private fun HttpRequestBuilder.authorize(
        id: String,
        tokens: TraktTokens,
    ) {
        header("trakt-api-version", "2")
        header("trakt-api-key", id)
        bearerAuth(tokens.accessToken)
    }
}

/** Episodes belong to their show and season, as the ids of episodes are not always known. */
internal fun createHistory(scrobbles: List<QueuedScrobble>): JsonObject {
    val episodes = scrobbles.mapNotNull { scrobble ->
        (scrobble.title as? ScrobbleTitle.Episode)?.let { it to scrobble.playedAt.toString() }
    }
    return buildJsonObject {
        putJsonArray("movies") {
            scrobbles.forEach { scrobble ->
                val movie = scrobble.title as? ScrobbleTitle.Movie ?: return@forEach
                addJsonObject {
                    putTitle(movie)
                    put("watched_at", scrobble.playedAt.toString())
                }
            }
        }
        putJsonArray("shows") {
            episodes.groupBy { (episode, _) -> episode.show }.forEach { (show, ofShow) ->
                addJsonObject {
                    putTitle(show)
                    putJsonArray("seasons") {
                        ofShow.groupBy { (episode, _) -> episode.season }.forEach { (season, ofSeason) ->
                            addJsonObject {
                                put("number", season)
                                putJsonArray("episodes") {
                                    ofSeason.forEach { (episode, watchedAt) ->
                                        addJsonObject {
                                            put("number", episode.number)
                                            put("watched_at", watchedAt)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun JsonObjectBuilder.putTitle(title: ScrobbleTitle.Movie) {
    put("title", title.title)
    title.year?.let { put("year", it) }
    putJsonObject("ids") {
        title.tmdbId?.let { put("tmdb", it) }
        title.imdbId?.let { put("imdb", it) }
    }
}

@Serializable
private class TraktDeviceCode(
    @SerialName("device_code")
    val deviceCode: String,
    @SerialName("user_code")
    val userCode: String,
    @SerialName("verification_url")
    val url: String,
    val interval: Int,
)

@Serializable
private class TraktTokens(
    @SerialName("access_token")
    val accessToken: String,
    @SerialName("refresh_token")
    val refreshToken: String,
    @SerialName("created_at")
    val createdAt: Long,
    /** In seconds. */
    @SerialName("expires_in")
    val expiresIn: Long,
)

@Serializable
private class TraktSettings(
    val user: TraktUser,
)

@Serializable
private class TraktUser(
    @SerialName("username")
    val name: String,
)
