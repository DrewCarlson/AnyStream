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
package anystream.acquisition.download

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headers
import io.ktor.http.parseQueryString
import kotlinx.coroutines.delay
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import qbittorrent.models.QBittorrentPrefs
import qbittorrent.models.ServerState
import qbittorrent.models.Torrent
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal const val QBITTORRENT_PASSWORD = "hidden-password"
internal const val QBITTORRENT_KEY = "qbt_hidden-key"
private const val PASSKEY = "hidden-passkey"
internal const val FREE_BYTES = 123_456_789_000L

internal enum class QBittorrentVersion(
    val app: String,
    val api: String,
) {
    V5_0("v5.0.4", "2.11.2"),
    V5_2("v5.2.4", "2.15.1"),
    V5_3("v5.3.2", "2.16.2"),
    ;

    /** Statuses instead of texts, JSON for added torrents, and API keys. */
    val isNew: Boolean get() = this != V5_0
}

internal class FakeTorrent(
    var hash: String,
    var state: String = "downloading",
    var category: String = "",
    var tags: String = "",
    var size: Long = 1_000,
    var left: Long = 1_000,
    var infohashV1: String = hash,
    var infohashV2: String = "",
    var error: String = "",
    var savePath: String = "/downloads",
)

/** The parts of qBittorrent's Web API that the server uses. */
internal class FakeQBittorrent(
    private val version: QBittorrentVersion,
    private val hasPassword: Boolean = true,
    private val password: String = QBITTORRENT_PASSWORD,
) {
    val torrents = CopyOnWriteArrayList<FakeTorrent>()
    val categories = linkedMapOf<String, String>()
    val changes = CopyOnWriteArrayList<Pair<String, Map<String, String>>>()
    val paths = CopyOnWriteArrayList<String>()
    var apiVersion = version.api
    var isBlocked = false
    var maxRatioAction = 0
    var broken: String? = null
    var freeBytes = FREE_BYTES
    var loginTime = Duration.ZERO

    /** What a new torrent looks like, null to refuse it. */
    var createTorrent: (Map<String, String>) -> FakeTorrent? = { null }

    private var session = 0
    private var hasSession = false
    private val cookie = if (version.isNew) "QBT_SID_8080" else "SID"
    val logins: Int get() = paths.count { it == "auth/login" }

    fun endSession() {
        hasSession = false
    }

    val engine = MockEngine { request ->
        val path = request.url.encodedPath.removePrefix("/api/v2/")
        paths += path
        val form = request.readForm()
        val (status, body) = when {
            path == "auth/login" -> {
                delay(loginTime)
                logIn(form)
            }

            !isAllowed(request) -> {
                HttpStatusCode.Forbidden to "Forbidden"
            }

            broken != null -> {
                HttpStatusCode.OK to broken.orEmpty()
            }

            else -> {
                answer(
                    path,
                    request.url.parameters
                        .entries()
                        .associate { it.key to it.value.last() },
                    form,
                )
            }
        }
        val type = if (body.startsWith("{") || body.startsWith("[")) ContentType.Application.Json else ContentType.Text.Plain
        respond(
            body,
            status,
            headers {
                append(HttpHeaders.ContentType, type.toString())
                if (path == "auth/login" && hasSession) append(HttpHeaders.SetCookie, "$cookie=session$session; path=/")
            },
        )
    }

    private fun isAllowed(request: HttpRequestData): Boolean {
        val authorization = request.headers[HttpHeaders.Authorization]
        return when {
            !hasPassword -> true
            version.isNew && authorization != null -> authorization == "Bearer $QBITTORRENT_KEY"
            else -> hasSession && "$cookie=session$session" in request.headers[HttpHeaders.Cookie].orEmpty()
        }
    }

    private fun logIn(form: Map<String, String>): Pair<HttpStatusCode, String> {
        if (isBlocked) return HttpStatusCode.Forbidden to "Your IP address has been banned after too many failed authentication attempts."
        hasSession = !hasPassword || (form["username"] == "admin" && form["password"] == password)
        if (hasSession) session++
        return when {
            hasSession -> if (version.isNew) HttpStatusCode.NoContent to "" else HttpStatusCode.OK to "Ok."
            version.isNew -> HttpStatusCode.Unauthorized to "Unauthorized"
            else -> HttpStatusCode.OK to "Fails."
        }
    }

    private fun answer(
        path: String,
        query: Map<String, String>,
        form: Map<String, String>,
    ): Pair<HttpStatusCode, String> {
        val hashes = (query["hashes"] ?: form["hashes"])?.split("|").orEmpty()
        val body = when (path) {
            "app/version" -> {
                version.app
            }

            "app/webapiVersion" -> {
                apiVersion
            }

            "app/defaultSavePath" -> {
                "/downloads"
            }

            "app/preferences" -> {
                preferences().toString()
            }

            "sync/maindata" -> {
                """{"rid":1,"full_update":true,"torrents":{},"categories":{},"tags":[],"server_state":${serverState()}}"""
            }

            "torrents/categories" -> {
                categories.entries.joinToString(",", "{", "}") { """"${it.key}":{"name":"${it.key}","savePath":"${it.value}"}""" }
            }

            "torrents/info" -> {
                torrents
                    .filter { hashes.isEmpty() || it.hash in hashes }
                    .filter { query["category"] == null || it.category == query["category"] }
                    .filter { query["tag"] == null || query["tag"] in it.tags.split(", ") }
                    .joinToString(",", "[", "]") { describe(it).toString() }
            }

            "torrents/files" -> {
                """[
                    {"index":0,"name":"Movie/Movie.mkv","size":900,"progress":0.5,"priority":1,"piece_range":[0,1],"availability":1},
                    {"index":1,"name":"Movie/Movie.txt","size":100,"progress":0,"priority":0,"piece_range":[1,1],"availability":1}
                ]"""
            }

            else -> {
                changes += path to form
                return change(path, form, hashes)
            }
        }
        return HttpStatusCode.OK to body
    }

    private fun change(
        path: String,
        form: Map<String, String>,
        hashes: List<String>,
    ): Pair<HttpStatusCode, String> {
        when (path) {
            "torrents/add" -> {
                val added = createTorrent(form)?.also(torrents::add)
                return when {
                    !version.isNew -> {
                        HttpStatusCode.OK to if (added == null) "Fails." else "Ok."
                    }

                    added == null -> {
                        HttpStatusCode.Conflict to "Conflict"
                    }

                    else -> {
                        HttpStatusCode.OK to
                            """{"added_torrent_ids":["${added.hash}"],"success_count":1,"pending_count":0,"failure_count":0}"""
                    }
                }
            }

            "torrents/createCategory" -> {
                categories[form.getValue("category")] = form.getValue("savePath")
            }

            "torrents/delete" -> {
                torrents.removeIf { it.hash in hashes }
            }

            "torrents/start", "torrents/stop", "torrents/filePrio" -> {}

            else -> {
                return HttpStatusCode.NotFound to "Not Found"
            }
        }
        return HttpStatusCode.OK to ""
    }

    private fun describe(torrent: FakeTorrent): JsonObject =
        emptyAnswer(Torrent.serializer().descriptor) {
            put("hash", torrent.hash)
            put("infohash_v1", torrent.infohashV1)
            put("infohash_v2", torrent.infohashV2)
            put("name", "Movie")
            put("state", torrent.state)
            put("category", torrent.category)
            put("tags", torrent.tags)
            put("size", torrent.size)
            put("amount_left", torrent.left)
            put("completed", torrent.size - torrent.left)
            put("added_on", 1_766_830_000)
            put("eta", 8_640_000)
            put("seeding_time", 60)
            put("ratio", 1.5)
            put("num_complete", 7)
            put("has_metadata", torrent.state != "metaDL")
            put("private", true)
            put("save_path", torrent.savePath)
            put("tracker", "https://tracker.test/$PASSKEY/announce")
            put("magnet_uri", "magnet:?xt=urn:btih:${torrent.hash}&tr=https://tracker.test/$PASSKEY")
            put("error", torrent.error)
        }

    private fun preferences(): JsonObject =
        emptyAnswer(QBittorrentPrefs.serializer().descriptor) {
            put("max_ratio_enabled", true)
            put("max_ratio_act", maxRatioAction)
            put("mail_notification_password", QBITTORRENT_PASSWORD)
        }

    private fun serverState(): JsonObject = emptyAnswer(ServerState.serializer().descriptor) { put("free_space_on_disk", freeBytes) }
}

/** Everything that has to be there, with the values of [build] in place of zeros and empty texts. */
private fun emptyAnswer(
    descriptor: SerialDescriptor,
    build: JsonObjectBuilder.() -> Unit,
): JsonObject =
    buildJsonObject {
        (0 until descriptor.elementsCount).filterNot(descriptor::isElementOptional).forEach { index ->
            val element = descriptor.getElementDescriptor(index)
            val value = when (element.kind) {
                PrimitiveKind.BOOLEAN -> JsonPrimitive(false)
                PrimitiveKind.STRING -> JsonPrimitive("")
                SerialKind.ENUM -> JsonPrimitive(element.getElementName(0))
                StructureKind.LIST -> JsonArray(emptyList())
                StructureKind.MAP, StructureKind.CLASS -> JsonObject(emptyMap())
                else -> JsonPrimitive(0)
            }
            put(descriptor.getElementName(index), value)
        }
        build()
    }

/** @return the fields of a form, and the names of uploaded files with "file" as the key. */
internal suspend fun HttpRequestData.readForm(): Map<String, String> {
    val content = body
    if (content !is MultiPartFormDataContent) {
        return parseQueryString(content.toByteArray().decodeToString()).entries().associate { it.key to it.value.last() }
    }
    return content
        .toByteArray()
        .toString(Charsets.ISO_8859_1)
        .split("--${content.boundary}")
        .mapNotNull { part ->
            val name = Regex("[; ]name=\"?([^\";\r\n]+)").find(part)?.groupValues?.get(1) ?: return@mapNotNull null
            val fileName = Regex("filename=\"?([^\";\r\n]+)").find(part)?.groupValues?.get(1)
            if (fileName != null) "file" to fileName else name to part.substringAfter("\r\n\r\n").removeSuffix("\r\n")
        }.toMap()
}

internal fun qBittorrentClient(
    server: FakeQBittorrent,
    password: String? = QBITTORRENT_PASSWORD,
    username: String? = "admin",
    folder: String? = null,
    guard: LoginGuard = LoginGuard(),
) = QBittorrentDownloadClient(
    DownloadClientConfig("client", "qBittorrent", "http://qbittorrent.test:8080", username, password, "anystream", folder),
    server.engine,
    guard,
    lookupWait = 1.milliseconds,
)
