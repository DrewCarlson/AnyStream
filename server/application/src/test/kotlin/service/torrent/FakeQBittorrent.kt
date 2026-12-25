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
package anystream.service.torrent

import anystream.config.AnyStreamConfig
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.util.concurrent.CopyOnWriteArrayList

internal const val KNOWN_HASH = "0123456789abcdef0123456789abcdef01234567"
internal const val NEW_HASH = "89abcdef0123456789abcdef0123456789abcdef"

private const val NUMBERS =
    "added_on amount_left availability completed completion_on dl_limit dlspeed downloaded downloaded_session eta last_activity " +
        "max_ratio max_seeding_time num_complete num_incomplete num_leechs num_seeds priority progress ratio ratio_limit " +
        "seeding_time seeding_time_limit seen_complete size time_active total_size up_limit uploaded uploaded_session upspeed"
private const val FILE =
    """{"index":0,"name":"Movie.mkv","size":10,"progress":0.5,"priority":1,"piece_range":[0,1],"availability":1}"""
private val FLAGS = listOf("auto_tmm", "f_l_piece_prio", "force_start", "seq_dl", "super_seeding")
private val TEXTS = listOf("category", "content_path", "magnet_uri", "save_path", "tags", "tracker")

/** A torrent as the API of qBittorrent describes it. */
internal fun torrentJson(hash: String): String {
    val fields = NUMBERS.split(" ").map { "\"$it\":0" } +
        FLAGS.map { "\"$it\":false" } +
        TEXTS.map { "\"$it\":\"\"" } +
        listOf("\"hash\":\"$hash\"", "\"name\":\"Movie\"", "\"state\":\"downloading\"")
    return fields.joinToString(",", "{", "}")
}

/** The API of qBittorrent 5 with one torrent, for the user "admin" with the password "secret". */
internal class FakeQBittorrent {
    /** What was changed, with the form that was sent. */
    val changes = CopyOnWriteArrayList<Pair<String, String>>()

    @Volatile
    private var isLoggedIn = false

    suspend fun answer(
        scope: MockRequestHandleScope,
        request: HttpRequestData,
    ): HttpResponseData =
        with(scope) {
            val action = request.url.encodedPath.removePrefix("/api/v2/")
            val form = request.body.toByteArray().decodeToString()
            when {
                action == "auth/login" -> {
                    isLoggedIn = form == "username=admin&password=secret"
                    respond(if (isLoggedIn) "Ok." else "Fails.")
                }

                !isLoggedIn -> {
                    respond("Forbidden", HttpStatusCode.Forbidden)
                }

                action == "torrents/info" -> {
                    val hashes = request.url.parameters["hashes"]
                    val isShown = hashes.isNullOrEmpty() || KNOWN_HASH in hashes.split("|")
                    respondJson(if (isShown) "[${torrentJson(KNOWN_HASH)}]" else "[]")
                }

                action == "torrents/files" -> {
                    respondJson("[$FILE]")
                }

                action in setOf("torrents/add", "torrents/stop", "torrents/start", "torrents/delete") -> {
                    changes += action to form
                    respond("Ok.")
                }

                else -> {
                    respond("Not Found", HttpStatusCode.NotFound)
                }
            }
        }

    fun connect(password: String = "secret"): Torrents = torrentsOf(MockEngine { answer(this, it) }, password)

    private fun MockRequestHandleScope.respondJson(body: String) =
        respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
}

internal fun torrentsOf(
    engine: MockEngine,
    password: String = "secret",
) = Torrents(createQBittorrentClient(AnyStreamConfig.QbittorrentCredentials("http://qbittorrent.test/", "admin", password), engine))
