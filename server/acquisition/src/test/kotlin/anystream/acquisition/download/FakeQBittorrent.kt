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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import qbittorrent.models.QBittorrentPrefs
import qbittorrent.models.ServerState
import qbittorrent.models.Torrent
import java.io.IOException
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
    V5_0("v5.0.5", "2.11.2"),
    V5_1("v5.1.4", "2.11.4"),
    V5_2("v5.2.4", "2.15.1"),
    V5_3("v5.3.2", "2.16.2"),
    ;

    /** Statuses instead of texts, JSON for added torrents, and API keys. */
    val isNew: Boolean get() = this >= V5_2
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
    var savePath: String = "/downloads",
    var name: String = "Movie",
    /** Where it loads to, before it moves the files to [savePath]. */
    var downloadPath: String = "",
    /** Where the files really are. */
    var folder: String = savePath,
    var hasMetadata: Boolean = state != "metaDL",
) {
    /** Null when this version doesn't say it. */
    var isPrivate: Boolean? = true
    var ratio = 1.5
    var seedingSeconds = 60L

    /** Null for a fixed list that doesn't change. */
    var files: List<FakeTorrentFile>? = null
        set(value) {
            field = value
            count()
        }

    /** The metadata has arrived, after which qBittorrent stops when it was told so. */
    fun findMetadata(
        name: String,
        vararg files: FakeTorrentFile,
    ) {
        this.name = name
        this.files = files.toList()
        hasMetadata = true
        state = "stoppedDL"
    }

    /** Loads a share of all wanted files. */
    fun load(share: Double) {
        files?.filter { it.isWanted }?.forEach { it.left = (it.size * (1 - share)).toLong() }
        count()
        state = if (share == 1.0) "uploading" else "downloading"
    }

    /** qBittorrent only counts what is wanted. */
    fun count() {
        val wanted = files?.filter { it.isWanted } ?: return
        size = wanted.sumOf { it.size }
        left = wanted.sumOf { it.left }
    }
}

internal class FakeTorrentFile(
    val path: String,
    val size: Long,
) {
    var left = size
    var isWanted = true
}

/** The parts of qBittorrent's Web API that the server uses. */
internal class FakeQBittorrent(
    private val version: QBittorrentVersion,
    private val hasPassword: Boolean = true,
    var password: String = QBITTORRENT_PASSWORD,
) {
    /** What this version really answered. */
    private val recorded: JsonObject = checkNotNull(javaClass.getResource("/qbittorrent-answers/${version.app.drop(1)}.json")).let {
        Json.parseToJsonElement(it.readText()).jsonObject
    }
    val torrents = CopyOnWriteArrayList<FakeTorrent>()
    val categories = linkedMapOf<String, String>()
    val changes = CopyOnWriteArrayList<Pair<String, Map<String, String>>>()
    val paths = CopyOnWriteArrayList<String>()

    /** Warnings of its log, the only place that tells why a torrent failed. */
    val warnings = CopyOnWriteArrayList<String>()
    var apiVersion = version.api
    var isBlocked = false
    var maxRatioAction = 0
    var broken: String? = null
    var freeBytes = FREE_BYTES
    var loginTime = Duration.ZERO
    var isUnreachable = false

    /** Requests that are answered with an error. */
    val refused = mutableSetOf<String>()

    /** How many requests to delete something are accepted without doing it. */
    var ignoredDeletes = 0

    /** What a new torrent looks like, null to refuse it. */
    var createTorrent: (Map<String, String>) -> FakeTorrent? = { null }

    /** With the path of each request, before it's answered. */
    var beforeAnswer: suspend (String) -> Unit = {}
    var beforeChange: () -> Unit = {}
    var afterChange: () -> Unit = {}
    private var session = 0
    private var hasSession = false
    private val cookie = if (version.isNew) "QBT_SID_8080" else "SID"
    val logins: Int get() = paths.count { it == "auth/login" }

    fun endSession() {
        hasSession = false
    }

    val engine = MockEngine { request ->
        if (isUnreachable) throw IOException("Connection refused")
        val path = request.url.encodedPath.removePrefix("/api/v2/")
        paths += path
        beforeAnswer(path)
        val form = request.readForm()
        val (status, body) = when {
            path == "auth/login" -> {
                delay(loginTime)
                logIn(form)
            }

            !isAllowed(request) -> {
                HttpStatusCode.Forbidden to "Forbidden"
            }

            path in refused -> {
                HttpStatusCode.Conflict to "Conflict"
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

            "log/main" -> {
                warnings
                    .mapIndexed { index, text ->
                        buildJsonObject {
                            put("id", index)
                            put("message", text)
                            put("timestamp", 1_766_830_000)
                            put("type", 4)
                        }
                    }.toString()
            }

            "torrents/categories" -> {
                categories.entries.joinToString(",", "{", "}") { """"${it.key}":{"name":"${it.key}","savePath":"${it.value}"}""" }
            }

            "torrents/info" -> {
                torrents
                    .filter { hashes.isEmpty() || it.hash in hashes }
                    .filter { query["category"] == null || it.category == query["category"] || isBelow(it.category, query["category"]) }
                    .filter { query["tag"] == null || query["tag"] in it.tags.split(", ") }
                    .joinToString(",", "[", "]") { describe(it).toString() }
            }

            "torrents/files" -> {
                if (torrents.none { it.hash == query["hash"] }) return HttpStatusCode.NotFound to "Not Found"
                torrents
                    .find {
                        it.hash == query["hash"]
                    }?.files
                    ?.let(::describe) ?: """[
                    {"index":0,"name":"Movie/Movie.mkv","size":900,"progress":0.5,"priority":1,"piece_range":[0,1],"availability":1},
                    {"index":1,"name":"Movie/Movie.txt","size":100,"progress":0,"priority":0,"piece_range":[1,1],"availability":1}
                ]"""
            }

            else -> {
                beforeChange()
                changes += path to form
                return change(path, form, hashes).also { afterChange() }
            }
        }
        return HttpStatusCode.OK to body
    }

    /** All categories can have others below them since 5.2. */
    private fun isBelow(
        category: String,
        parent: String?,
    ): Boolean = version.isNew && !parent.isNullOrEmpty() && category.startsWith("$parent/")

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
                val name = form.getValue("category")
                if ("//" in name) return HttpStatusCode.Conflict to "Incorrect category name"
                if (name in categories) return HttpStatusCode.Conflict to "Unable to create category"
                categories[name] = form.getValue("savePath")
            }

            "torrents/delete" -> {
                if (ignoredDeletes > 0) ignoredDeletes-- else torrents.removeIf { it.hash in hashes }
            }

            "torrents/start" -> {
                torrents.filter { it.hash in hashes }.forEach {
                    if (it.state == "stoppedDL") it.state = "downloading"
                    if (it.state == "stoppedUP") it.state = "uploading"
                }
            }

            // It doesn't look for missing files by itself, whether or not it's started.
            "torrents/recheck" -> {
                torrents.filter { it.hash in hashes && it.state == "missingFiles" }.forEach {
                    it.state = if (it.left > 0) "stoppedDL" else "stoppedUP"
                }
            }

            "torrents/stop" -> {
                torrents.filter { it.hash in hashes }.forEach { it.state = if (it.left > 0) "stoppedDL" else "stoppedUP" }
            }

            "torrents/filePrio" -> {
                val indexes = form.getValue("id").split("|").map { it.toInt() }
                torrents.find { it.hash == form["hash"] }?.run {
                    indexes.forEach { files?.get(it)?.isWanted = form["priority"] != "0" }
                    count()
                }
            }

            "torrents/deleteTags" -> {}

            else -> {
                return HttpStatusCode.NotFound to "Not Found"
            }
        }
        return HttpStatusCode.OK to ""
    }

    private fun describe(files: List<FakeTorrentFile>): String =
        files
            .mapIndexed { index, file ->
                buildJsonObject {
                    put("index", index)
                    put("name", file.path)
                    put("size", file.size)
                    put("progress", if (file.size == 0L) 1.0 else (file.size - file.left).toDouble() / file.size)
                    put("priority", if (file.isWanted) 1 else 0)
                    put("piece_range", JsonArray(listOf(JsonPrimitive(0), JsonPrimitive(1))))
                    put("availability", 1)
                }
            }.let { JsonArray(it).toString() }

    private fun describe(torrent: FakeTorrent): JsonObject =
        recorded.getValue("torrent").jsonObject.with {
            put("hash", torrent.hash)
            put("infohash_v1", torrent.infohashV1)
            put("infohash_v2", torrent.infohashV2)
            put("name", torrent.name)
            put("state", torrent.state)
            put("category", torrent.category)
            put("tags", torrent.tags)
            put("size", torrent.size)
            put("amount_left", torrent.left)
            put("completed", torrent.size - torrent.left)
            put("added_on", 1_766_830_000)
            put("eta", 8_640_000)
            put("seeding_time", torrent.seedingSeconds)
            put("ratio", torrent.ratio)
            put("num_complete", 7)
            put("has_metadata", torrent.hasMetadata)
            put("private", if (torrent.hasMetadata) JsonPrimitive(torrent.isPrivate) else JsonNull)
            put("save_path", torrent.savePath)
            put("download_path", torrent.downloadPath)
            put("content_path", if (torrent.hasMetadata) "${torrent.folder}/${torrent.name}" else "")
            put("tracker", "https://tracker.test/$PASSKEY/announce")
            put("magnet_uri", "magnet:?xt=urn:btih:${torrent.hash}&tr=https://tracker.test/$PASSKEY")
        }

    private fun preferences(): JsonObject =
        recorded.getValue("preferences").jsonObject.with {
            put("max_ratio_enabled", true)
            put("max_ratio_act", maxRatioAction)
            put("mail_notification_password", QBITTORRENT_PASSWORD)
        }

    private fun serverState(): JsonObject = recorded.getValue("server_state").jsonObject.with { put("free_space_on_disk", freeBytes) }
}

private fun JsonObject.with(build: JsonObjectBuilder.() -> Unit): JsonObject = JsonObject(this + buildJsonObject(build))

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
