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
import anystream.models.api.ScrobbleService.LASTFM
import anystream.settings.ServerSettings
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.http.HttpMethod
import io.ktor.http.Parameters
import io.ktor.http.URLBuilder
import io.ktor.http.isSuccess
import kotlinx.serialization.Serializable
import java.security.MessageDigest
import kotlin.time.Duration.Companion.seconds

private const val API = "https://ws.audioscrobbler.com/2.0/"
private const val LOGIN_PAGE = "https://www.last.fm/api/auth/"

/** Last.fm refuses shorter tracks. */
private val MIN_DURATION = 30.seconds

private const val INVALID_LOGIN = 4
private const val INVALID_PARAMETERS = 6
private const val INVALID_SESSION = 9
private const val INVALID_KEY = 10
private const val INVALID_SIGNATURE = 13
private const val NOT_ALLOWED_YET = 14
private const val TOKEN_EXPIRED = 15
private const val SUSPENDED_KEY = 26

/** See https://www.last.fm/api/desktopauth and https://www.last.fm/api/scrobbling. The credentials are the key of a session. */
@SingleIn(ServerScope::class)
@Inject
class LastFm(
    private val http: ScrobbleHttp,
    private val settings: SettingsDao,
) : PageLoginClient {
    private suspend fun findKey() = settings.get(ServerSettings.LastFmKey)

    private suspend fun findSecret() = settings.get(ServerSettings.LastFmSecret)

    override suspend fun isAvailable(): Boolean = findKey().isNotEmpty() && findSecret().isNotEmpty()

    override suspend fun startLogin(): PageLoginClient.Page {
        val token = call("auth.getToken").token ?: throw unavailable(LASTFM)
        val key = findKey()
        val address = URLBuilder(LOGIN_PAGE).apply {
            parameters.append("api_key", key)
            parameters.append("token", token)
        }
        return PageLoginClient.Page(address.buildString(), code = null, secret = token, interval = 5.seconds)
    }

    override suspend fun finishLogin(secret: String): ConnectedAccount? {
        val answer = call("auth.getSession", mapOf("token" to secret), expects = NOT_ALLOWED_YET)
        if (answer.error == NOT_ALLOWED_YET) return null
        val session = answer.session ?: throw unavailable(LASTFM)
        return ConnectedAccount(session.name, session.key)
    }

    override suspend fun send(
        credentials: String,
        scrobbles: List<QueuedScrobble>,
    ) {
        val parameters = buildMap {
            put("sk", credentials)
            scrobbles
                .map { it.title as ScrobbleTitle.Track to it.playedAt }
                .filter { (track, _) -> track.duration.let { it == null || it > MIN_DURATION } }
                .forEachIndexed { index, (track, playedAt) ->
                    put("artist[$index]", track.artist)
                    put("track[$index]", track.title)
                    put("timestamp[$index]", playedAt.epochSeconds.toString())
                    if (track.album.isNotEmpty()) put("album[$index]", track.album)
                    if (track.albumArtist.isNotEmpty()) put("albumArtist[$index]", track.albumArtist)
                    track.number?.let { put("trackNumber[$index]", it.toString()) }
                    track.duration?.let { put("duration[$index]", it.inWholeSeconds.toString()) }
                }
        }
        if ("track[0]" in parameters) call("track.scrobble", parameters)
    }

    /** Why these can't be used, null when they can. */
    suspend fun findProblem(
        key: String,
        secret: String,
    ): String? =
        try {
            call("auth.getToken", key = key, secret = secret)
            null
        } catch (e: ScrobbleException) {
            if (e.isKeyRejected) "Last.fm rejected the API key or the shared secret." else "Couldn't reach Last.fm. Try again later."
        }

    /** @param expects an error that the caller handles. */
    private suspend fun call(
        method: String,
        parameters: Map<String, String> = emptyMap(),
        expects: Int? = null,
        key: String? = null,
        secret: String? = null,
    ): LastFmAnswer {
        val signed = parameters + mapOf("method" to method, "api_key" to (key ?: findKey()))
        val signature = signLastFm(signed, secret ?: findSecret())
        val answer = http.request(LASTFM) {
            this.method = HttpMethod.Post
            url(API)
            setBody(
                FormDataContent(
                    Parameters.build {
                        signed.forEach { (name, value) -> append(name, value) }
                        append("api_sig", signature)
                        append("format", "json")
                    },
                ),
            )
        }
        val content = answer.decode<LastFmAnswer>(LASTFM)
        return when (content.error) {
            null -> if (answer.status.isSuccess()) content else throw unavailable(LASTFM, answer.retryAfter)
            expects -> content
            INVALID_LOGIN, INVALID_SESSION, TOKEN_EXPIRED -> throw loginRejected(LASTFM)
            INVALID_PARAMETERS -> throw titlesRejected(LASTFM)
            INVALID_KEY, INVALID_SIGNATURE, SUSPENDED_KEY -> throw keyRejected(LASTFM)
            else -> throw unavailable(LASTFM, answer.retryAfter)
        }
    }
}

/** All names and values in the order of the names, followed by the [secret]. */
internal fun signLastFm(
    parameters: Map<String, String>,
    secret: String,
): String {
    val text = parameters.toSortedMap().entries.joinToString("") { it.key + it.value } + secret
    return MessageDigest.getInstance("MD5").digest(text.encodeToByteArray()).toHexString()
}

@Serializable
private class LastFmAnswer(
    val error: Int? = null,
    val token: String? = null,
    val session: LastFmSession? = null,
)

@Serializable
private class LastFmSession(
    val name: String,
    val key: String,
)
