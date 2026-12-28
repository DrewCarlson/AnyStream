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
package anystream.service.imports.programs

import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonArrayBuilder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.net.ConnectException
import java.util.concurrent.CopyOnWriteArrayList

internal const val RADARR = "http://radarr.test:7878"
internal const val SONARR = "http://sonarr.test:8989"
internal const val PROWLARR = "http://prowlarr.test:9696"
internal const val RADARR_KEY = "5ec7e7a11ce0000000000000000a11ce"
internal const val SONARR_KEY = "5ec7e7c0c0000000000000000000c0c0"
internal const val PROWLARR_KEY = "5ec7e7b0b0000000000000000000b0b0"

/** What must never get out of the answers of the programs. */
internal val PROGRAM_SECRETS =
    listOf(RADARR_KEY, SONARR_KEY, PROWLARR_KEY, "client-login", "client-password", "site-cookie", "site-passkey", "site-user")

/** Only answers what may be asked. Everything else is remembered, as the server could hide the error. */
internal abstract class FakeProgram(
    private val host: String,
    private val key: String,
    private val paths: Set<String>,
) {
    val requests = CopyOnWriteArrayList<HttpRequestData>()
    private val mistakes = CopyOnWriteArrayList<String>()

    @Volatile
    var isRunning = true

    /** Answers with another status than 200. */
    @Volatile
    var status: HttpStatusCode? = null

    /** Something that nobody expects. */
    @Volatile
    var failure: Throwable? = null

    fun isFor(request: HttpRequestData): Boolean = request.url.host == host

    fun answer(
        scope: MockRequestHandleScope,
        request: HttpRequestData,
    ): HttpResponseData {
        requests += request
        val path = request.url.encodedPath
        if (request.method != HttpMethod.Get) mistakes += "${request.method.value} $path"
        if (path !in paths && path != "/ping") mistakes += "Unknown path $path"
        if (key in "${request.url}") mistakes += "The key is in the address"
        if (!isRunning) throw ConnectException("Connection refused")
        if (path == "/ping") {
            if (request.headers["X-Api-Key"] != null) mistakes += "The key was sent to /ping"
            return scope.respondJson("""{"status":"OK"}""")
        }
        failure?.let { throw it }
        status?.let { return scope.respond("", it, headersOf(HttpHeaders.Location, "http://elsewhere.test/")) }
        if (request.headers["X-Api-Key"] != key) return scope.respond("", HttpStatusCode.Unauthorized)
        return scope.respondJson(find(path, request) ?: return scope.respond("", HttpStatusCode.NotFound))
    }

    fun shouldOnlyBeRead() = withClue("Not allowed") { mistakes.shouldBeEmpty() }

    protected abstract fun find(
        path: String,
        request: HttpRequestData,
    ): String?

    private fun MockRequestHandleScope.respondJson(text: String) =
        respond(text, headers = headersOf(HttpHeaders.ContentType, "application/json"))
}

internal class FakeFile(
    val id: Int,
    val path: String,
    val size: Long = 1_000,
    val quality: Int = 3,
    val sceneName: String? = null,
    val originalFilePath: String? = null,
    val isEmbedded: Boolean = true,
)

internal data class FakeMovie(
    val tmdbId: Int,
    val title: String,
    val id: Int = tmdbId + 1000,
    val isMonitored: Boolean = true,
    val availability: String = "released",
    val profileId: Int = 1,
    val path: String = "/movies/$title",
    val file: FakeFile? = null,
)

internal class FakeEvent(
    val type: Int,
    val movieId: Int,
    val sourceTitle: String = "",
    val downloadId: String? = null,
    val fileId: Int? = null,
    val reason: String? = null,
    val date: String = "2026-01-01T10:00:00Z",
)

internal class FakeRadarr :
    FakeProgram(
        host = "radarr.test",
        key = RADARR_KEY,
        paths = setOf(
            "system/status",
            "movie",
            "moviefile",
            "qualityprofile",
            "customformat",
            "releaseprofile",
            "delayprofile",
            "config/naming",
            "rootfolder",
            "remotepathmapping",
            "downloadclient",
            "indexer",
            "blocklist",
            "history",
            "queue/status",
            "tag",
        ).mapTo(mutableSetOf()) { "/api/v3/$it" },
    ) {
    var appName = "Radarr"
    var version = "5.14.0.9383"
    var movies: List<FakeMovie> = emptyList()

    /** The allowed qualities of the profiles, the worst first. */
    val profiles = mutableMapOf(1 to listOf(9, 3, 7))
    var formats: List<Pair<String, Int>> = emptyList()
    var events: List<FakeEvent> = emptyList()

    /** The ids of the entries with those of the movies. */
    var blocked: List<Pair<Int, Int>> = emptyList()
    var folderPattern = "{Movie Title} ({Release Year})"
    var filePattern = "{Movie Title} ({Release Year}) {Quality Full}"
    var category: String? = "radarr"

    /** Replaces the answer to one path. */
    val answers = mutableMapOf<String, String>()

    override fun find(
        path: String,
        request: HttpRequestData,
    ): String? {
        val name = path.removePrefix("/api/v3/")
        answers[name]?.let { return it }
        val parameters = request.url.parameters
        val answer: JsonElement? = when (name) {
            "system/status" -> {
                buildJsonObject {
                    put("appName", appName)
                    put("instanceName", "Movies")
                    put("version", version)
                    put("startupPath", "/app")
                }
            }

            "movie" -> {
                JsonArray(movies.map { it.toJson() })
            }

            "moviefile" -> {
                val ids = parameters.getAll("movieFileIds").orEmpty()
                JsonArray(movies.mapNotNull { movie -> movie.file?.takeIf { "${it.id}" in ids }?.toJson(movie.id) })
            }

            "qualityprofile" -> {
                JsonArray(profiles.map { (id, qualities) -> createProfile(id, qualities, formats, hasLanguage = true) })
            }

            "releaseprofile", "customformat", "remotepathmapping", "tag" -> {
                buildJsonArray { }
            }

            "delayprofile" -> {
                buildJsonArray {
                    addJsonObject {
                        put("preferredProtocol", "torrent")
                        put("torrentDelay", 60)
                        put("usenetDelay", 5)
                        put("order", 2147483647)
                        putJsonArray("tags") { }
                    }
                }
            }

            "config/naming" -> {
                buildJsonObject {
                    put("renameMovies", true)
                    put("colonReplacementFormat", "dash")
                    put("standardMovieFormat", filePattern)
                    put("movieFolderFormat", folderPattern)
                }
            }

            "rootfolder" -> {
                buildJsonArray { addJsonObject { put("path", "/movies") } }
            }

            "downloadclient" -> {
                buildJsonArray { addClient(category?.let { "movieCategory" to it }) }
            }

            "indexer" -> {
                buildJsonArray {
                    addSite(
                        1,
                        "Nyaa.si",
                        put = {
                            put("enableRss", true)
                            put("priority", 10)
                        },
                    ) {
                        field("baseUrl", JsonPrimitive("https://nyaa.si"))
                        field("minimumSeeders", JsonPrimitive(3))
                        field("seedCriteria.seedRatio", JsonPrimitive(1.5))
                        field("multiLanguages", buildJsonArray { add(4) })
                        field("cookie", JsonPrimitive("site-cookie"))
                    }
                }
            }

            "blocklist" -> {
                page(request, blocked) { (id, movieId) ->
                    put("id", id)
                    put("movieId", movieId)
                    put("sourceTitle", "Blocked.$id.1080p.WEB-DL.x264-GROUP")
                    put("date", "2026-01-01T10:00:00Z")
                    put("protocol", "torrent")
                    put("message", "It has a site-passkey")
                }
            }

            "history" -> {
                page(request, events.filter { "${it.type}" == parameters["eventType"] }) { event ->
                    put("movieId", event.movieId)
                    put("sourceTitle", event.sourceTitle)
                    put("date", event.date)
                    put("downloadId", event.downloadId)
                    putJsonObject("data") {
                        event.fileId?.let { put("fileId", "$it") }
                        event.reason?.let { put("reason", it) }
                        put("downloadUrl", "https://site.test/get?passkey=site-passkey")
                        put("guid", "site-passkey")
                    }
                }
            }

            "queue/status" -> {
                buildJsonObject { put("totalCount", 2) }
            }

            else -> {
                null
            }
        }
        return answer?.toString()
    }

    private fun FakeMovie.toJson(): JsonObject =
        buildJsonObject {
            put("id", id)
            put("title", title)
            put("year", 2000)
            put("tmdbId", tmdbId)
            put("path", path)
            put("monitored", isMonitored)
            put("minimumAvailability", availability)
            put("qualityProfileId", profileId)
            put("hasFile", file != null)
            put("movieFileId", file?.id ?: 0)
            putJsonObject("originalLanguage") {
                put("id", 1)
                put("name", "English")
            }
            put("overview", "Something about it.")
            file?.takeIf { it.isEmbedded }?.let { put("movieFile", it.toJson(id)) }
        }

    private fun FakeFile.toJson(movieId: Int) =
        buildJsonObject {
            put("id", id)
            put("movieId", movieId)
            put("path", path)
            put("size", size)
            put("dateAdded", "2026-01-01T10:00:05Z")
            put("sceneName", sceneName)
            originalFilePath?.let { put("originalFilePath", it) }
            putQuality(quality)
        }
}

internal class FakeProwlarr :
    FakeProgram(
        host = "prowlarr.test",
        key = PROWLARR_KEY,
        paths = setOf("/api/v1/system/status", "/api/v1/indexer", "/api/v1/appprofile"),
    ) {
    class Site(
        val id: Int,
        val name: String,
        val address: String,
        val isEnabled: Boolean = true,
        val priority: Int = 25,
        val definition: String = name.lowercase(),
        val searchLimit: Int? = null,
        /** 0 for a day, 1 for an hour. */
        val limitUnit: Int = 0,
        val minimumSeeders: Int? = null,
        val protocol: String? = null,
        val packSeedTime: Int? = null,
    )

    var sites: List<Site> = emptyList()

    override fun find(
        path: String,
        request: HttpRequestData,
    ): String? =
        when (path.removePrefix("/api/v1/")) {
            "system/status" -> """{"appName":"Prowlarr","version":"1.30.2"}"""
            "appprofile" -> """[{"id":1,"name":"Standard","minimumSeeders":4}]"""
            "indexer" -> buildJsonArray { sites.forEach { addSite(it) } }.toString()
            else -> null
        }

    private fun JsonArrayBuilder.addSite(site: Site) =
        addSite(
            site.id,
            site.name,
            put = {
                put("enable", site.isEnabled)
                put("priority", site.priority)
                put("definitionName", site.definition)
                put("appProfileId", 1)
                site.protocol?.let { put("protocol", it) }
                putJsonArray("indexerUrls") { add(site.address) }
            },
        ) {
            field("username", JsonPrimitive("site-user"))
            field("cookie", JsonPrimitive("site-cookie"))
            field("apiKey", JsonPrimitive("********"), "apiKey")
            site.searchLimit?.let { field("baseSettings.queryLimit", JsonPrimitive(it)) }
            field("baseSettings.limitsUnit", JsonPrimitive(site.limitUnit))
            site.minimumSeeders?.let { field("torrentBaseSettings.appMinimumSeeders", JsonPrimitive(it)) }
            field("torrentBaseSettings.seedTime", JsonPrimitive(120))
            site.packSeedTime?.let { field("torrentBaseSettings.packSeedTime", JsonPrimitive(it)) }
        }
}

internal fun createProfile(
    id: Int,
    qualities: List<Int>,
    formats: List<Pair<String, Int>>,
    hasLanguage: Boolean,
) = buildJsonObject {
    put("id", id)
    put("name", "Profile $id")
    put("upgradeAllowed", true)
    put("cutoff", qualities.last())
    putJsonArray("items") {
        addJsonObject {
            putJsonObject("quality") {
                put("id", 0)
                put("name", "Unknown")
            }
            putJsonArray("items") { }
            put("allowed", false)
        }
        qualities.forEach { quality ->
            addJsonObject {
                putJsonObject("quality") {
                    put("id", quality)
                    put("name", "Quality $quality")
                }
                putJsonArray("items") { }
                put("allowed", true)
            }
        }
    }
    putJsonArray("formatItems") {
        formats.forEach { (name, score) ->
            addJsonObject {
                put("format", 1)
                put("name", name)
                put("score", score)
            }
        }
    }
    if (hasLanguage) {
        putJsonObject("language") {
            put("id", -2)
            put("name", "Original")
        }
    }
}

/** @param category the name of its field and its value. */
internal fun JsonArrayBuilder.addClient(category: Pair<String, String>?) {
    addJsonObject {
        put("name", "qBittorrent")
        put("enable", true)
        put("protocol", "torrent")
        putJsonArray("fields") {
            field("username", JsonPrimitive("client-login"), "userName")
            field("password", JsonPrimitive("client-password"), "password")
            category?.let { (name, value) -> field(name, JsonPrimitive(value)) }
        }
    }
}

internal fun JsonObjectBuilder.putQuality(quality: Int) {
    putJsonObject("quality") {
        putJsonObject("quality") {
            put("id", quality)
            put("name", "Quality $quality")
        }
        putJsonObject("revision") {
            put("version", 1)
            put("real", 0)
            put("isRepack", false)
        }
    }
}

internal fun JsonArrayBuilder.addSite(
    id: Int,
    name: String,
    put: JsonObjectBuilder.() -> Unit,
    fields: JsonArrayBuilder.() -> Unit,
) {
    addJsonObject {
        put("id", id)
        put("name", name)
        put()
        putJsonArray("fields", fields)
    }
}

internal fun JsonArrayBuilder.field(
    name: String,
    value: JsonElement,
    privacy: String = "normal",
) {
    addJsonObject {
        put("name", name)
        put("value", value)
        put("privacy", privacy)
    }
}

internal fun <T> page(
    request: HttpRequestData,
    all: List<T>,
    describe: JsonObjectBuilder.(T) -> Unit,
): JsonObject {
    val size = request.url.parameters["pageSize"]!!.toInt()
    val page = request.url.parameters["page"]!!.toInt()
    return buildJsonObject {
        put("page", page)
        put("pageSize", size)
        put("totalRecords", all.size)
        putJsonArray("records") {
            all
                .asSequence()
                .drop((page - 1) * size)
                .take(size)
                .forEach { addJsonObject { describe(it) } }
        }
    }
}
