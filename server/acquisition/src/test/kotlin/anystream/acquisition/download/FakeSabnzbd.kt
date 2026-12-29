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
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.milliseconds

internal const val SABNZBD_KEY = "hidden-sabnzbd-key"
internal const val SABNZBD_NZB_KEY = "hidden-nzb-key"

/** The API of SABnzbd 5.2.0, as it was seen in the real one. See RealSabnzbdTest, which compares them. */
internal class FakeSabnzbd(
    private val version: String = "5.2.0",
) {
    val queue = CopyOnWriteArrayList<JsonObject>()
    val history = CopyOnWriteArrayList<JsonObject>()
    val archive = CopyOnWriteArrayList<JsonObject>()
    val categories = linkedMapOf("*" to "", "movies" to "Movies")
    val settings = mutableMapOf<String, String>(
        "enable_unrar" to "1",
        "history_retention_option" to "all",
        "language" to "en",
        "max_foldername_length" to "246",
        "no_dupes" to "0",
    )
    val requests = CopyOnWriteArrayList<Map<String, String>>()
    var sorters = "[]"
    var warnings = "[]"
    var completeFolder = "/downloads/complete"
    var isLocked = false
    var acceptsJobs = true
    var isUnreachable = false
    var isPaused = false
    var freeGigabytes = "161.5"

    /** Its news servers. */
    var servers = listOf(newsServer())

    /** Of the texts in its language. */
    var translations = emptyMap<String, String>()

    /** A job whose NZB it reads, so that it gets into the queue after a few requests. */
    var missing: JsonObject? = null
    var missesBefore = 0

    /** What the job has become when it's deleted from the queue, which is too late then. */
    var finished: JsonObject? = null

    /** How often the history is asked before a job has really stopped. */
    var stopsAfter = 2
    private val stopping = mutableMapOf<String, Int>()

    /** Without those that only read something. */
    val changes: List<Map<String, String>>
        get() = requests.map { it - "apikey" - "output" }.filter { "value" in it && it["mode"] != "get_files" }

    /** A job that was added, with some of its values changed. */
    fun change(
        id: String,
        build: JsonObjectBuilder.() -> Unit,
    ) = queue.replaceAll { job -> if (job.id == id) JsonObject(job + buildJsonObject(build)) else job }

    /** Everything is loaded, so the job gets from the queue into the history. */
    fun finish(
        id: String,
        status: String = "Completed",
        storage: String = "",
        message: String = "",
        activity: String = "",
    ) {
        val job = queue.find { it.id == id } ?: history.first { it.id == id }
        val name = job["filename"] ?: job.getValue("name")
        val category = job["cat"] ?: job.getValue("category")
        queue.removeIf { it.id == id }
        history.removeIf { it.id == id }
        history += slot(id) {
            put("name", name)
            put("category", category)
            put("status", status)
            // Without a folder, it would still be working on the job.
            put("storage", storage.ifEmpty { if (status == "Failed") "/downloads/incomplete/${name.jsonPrimitive.content}" else "" })
            put("fail_message", message)
            put("action_line", activity)
            put("loaded", status != "Queued" && storage.isEmpty())
            put("bytes", 104_857_600)
        }
    }

    val engine = MockEngine { request ->
        if (isUnreachable) throw IOException("Connection refused")
        val query = request.url.parameters
            .entries()
            .associate { it.key to it.value.last() }
        val parameters = query + request.readForm()
        requests += parameters
        val key = query["apikey"]
        val isAdding = parameters["mode"] == "addfile" || parameters["mode"] == "addurl"
        when {
            hosts?.contains(request.url.host) == false -> respond(
                "Access denied - Hostname verification failed: https://sabnzbd.org/hostname-check",
                HttpStatusCode.Forbidden,
            )

            parameters["mode"] == "version" -> respond("""{"version": "$version"}""")

            key == null -> respond("API Key Required", HttpStatusCode.Forbidden)

            key != SABNZBD_KEY && !(key == SABNZBD_NZB_KEY && isAdding) -> respond("API Key Incorrect", HttpStatusCode.Forbidden)

            else -> respond(answer(parameters))
        }
    }

    /** See host_whitelist in its settings. Null for all. */
    var hosts: Set<String>? = null

    private fun answer(parameters: Map<String, String>): String =
        when (parameters["mode"]) {
            "queue" -> {
                if ("name" in parameters) changeQueue(parameters) else showQueue(parameters)
            }

            "history" -> {
                if ("name" in parameters) changeHistory(parameters) else showHistory(parameters)
            }

            "addfile", "addurl" -> {
                add(parameters)
            }

            "get_config" -> {
                showSettings(parameters.getValue("section"), parameters["keyword"])
            }

            "set_config" -> {
                if (isLocked) {
                    error("Configuration locked")
                } else {
                    val name = parameters.getValue("name").lowercase()
                    categories[name] = parameters.getValue("dir")
                    """{"config":{"categories":[{"name":"$name","dir":"${parameters["dir"]}"}]}}"""
                }
            }

            "fullstatus" -> {
                """{"status":{"completedir":"${completeFolder.replace("\\", "\\\\")}","servers":${JsonArray(servers)}}}"""
            }

            "warnings" -> {
                """{"warnings":$warnings}"""
            }

            "get_files" -> {
                """{"files":[
                    {"status":"finished","mbleft":"0.00","mb":"0.05","bytes":"52161.00","filename":"b.par2","nzf_id":"SABnzbd_nzf_2"},
                    {"status":"active","mbleft":"1.00","mb":"98.50","bytes":"103287413.00","filename":"a.01","nzf_id":"SABnzbd_nzf_1"}
                ]}"""
            }

            "retry" -> {
                retry(parameters.getValue("value"))
            }

            "cancel_pp" -> {
                // It only looks at the first one.
                if (history.firstOrNull { it.isProcessed }?.id == parameters["value"]) {
                    stopping[parameters.getValue("value")] = stopsAfter
                    """{"status":true,"nzo_ids":["${parameters["value"]}"]}"""
                } else {
                    error("item does not exist")
                }
            }

            "translate" -> {
                buildJsonObject { put("value", translations[parameters["value"]] ?: parameters["value"]) }.toString()
            }

            else -> {
                error("not implemented")
            }
        }

    /** It gets back into the queue with the same id. */
    private fun retry(id: String): String {
        val job = history.find { it.id == id && it["status"] == JsonPrimitive("Failed") } ?: return error("no such job")
        history -= job
        queue += slot(id) {
            put("filename", job.getValue("name"))
            put("cat", job.getValue("category"))
            put("status", "Queued")
        }
        return """{"status":true,"nzo_id":"$id"}"""
    }

    private fun error(text: String) = """{"status":false,"error":"$text"}"""

    private fun List<JsonObject>.filterBy(
        parameters: Map<String, String>,
        category: String,
        name: String,
    ): JsonArray {
        fun JsonObject.value(key: String) = get(key)?.jsonPrimitive?.content.orEmpty()
        val start = parameters["start"]?.toInt() ?: 0
        return filter { parameters["cat"] == null || it.value(category) in parameters.getValue("cat").split(",") }
            .filter { parameters["nzo_ids"] == null || it.value("nzo_id") in parameters.getValue("nzo_ids").split(",") }
            .filter { it.value(name).contains(parameters["search"].orEmpty(), ignoreCase = true) }
            .drop(start)
            .take(parameters["limit"]?.toInt() ?: 10)
            .let(::JsonArray)
    }

    private fun showQueue(parameters: Map<String, String>): String {
        missing?.takeIf { --missesBefore <= 0 }?.let {
            queue += it
            missing = null
        }
        return buildJsonObject {
            put(
                "queue",
                buildJsonObject {
                    put("paused", isPaused)
                    put("diskspace2", freeGigabytes)
                    put("kbpersec", "1296.00")
                    put("slots", queue.filterBy(parameters, "cat", "filename"))
                },
            )
        }.toString()
    }

    private fun showHistory(parameters: Map<String, String>): String {
        stopping.replaceAll { _, left -> left - 1 }
        stopping.filterValues { it <= 0 }.forEach { (id, left) ->
            // For a moment it has failed without having a folder.
            history.replaceAll { job -> if (job.id == id) JsonObject(job + if (left == 0) FAILING else FAILED) else job }
            if (left < 0) stopping -= id
        }
        val isArchive = parameters["archive"] == "1"
        val jobs = if (isArchive) archive else history.sortedByDescending { it.isProcessed }
        val processed = jobs.filterBy(parameters - "limit" - "start" + ("limit" to "100000"), "category", "name").count {
            (it as JsonObject).isProcessed
        }
        val slots = jobs.filterBy(parameters, "category", "name")
        return """{"history":{"noofslots":${history.size},"ppslots":${if (isArchive) 0 else processed},"slots":$slots}}"""
    }

    private fun changeQueue(parameters: Map<String, String>): String {
        val id = parameters.getValue("value")

        // It claims that it has paused or resumed jobs that it doesn't have.
        var isDone = true
        when (parameters["name"]) {
            "delete" -> {
                val isRemoved = queue.removeIf { it.id == id }
                finished?.let(history::add)
                isDone = isRemoved && finished == null
                finished = null
            }

            "pause" -> {
                change(id) { put("status", "Paused") }
            }

            "resume" -> {
                change(id) { put("status", "Downloading") }
            }

            "rename" -> {
                change(id) { put("filename", parameters.getValue("value2")) }
            }

            "priority" -> {
                return """{"position":0}"""
            }
        }
        return if (isDone) """{"status":true,"nzo_ids":["$id"]}""" else """{"status":false,"nzo_ids":[]}"""
    }

    private fun changeHistory(parameters: Map<String, String>): String {
        val job = history.find { it.id == parameters["value"] }
        // It also answers like this when it ignores the request, as long as it works on the job.
        if (job != null && (!job.isProcessed || job["status"] == JsonPrimitive("Queued"))) {
            history -= job
            if (parameters["archive"] != "0" && !job.isProcessed) archive += job
        } else if (parameters["archive"] == "0") {
            archive.removeIf { it.id == parameters["value"] }
        }
        return """{"status":true}"""
    }

    private fun add(parameters: Map<String, String>): String {
        val link = parameters["name"]
        if (parameters["mode"] == "addurl" && link == null) return error("expects one parameter")
        if (!acceptsJobs) return """{"status":false,"nzo_ids":[]}"""
        val id = UUID.randomUUID().toString()
        // The parts of a form are read as Latin-1.
        val name = parameters.getValue("nzbname").let { if (link == null) it.toByteArray(Charsets.ISO_8859_1).decodeToString() else it }
        queue += slot(id) {
            put("cat", parameters["cat"].takeIf { it in categories } ?: "*")
            put(
                "status",
                when {
                    link != null -> "Grabbing"

                    parameters["priority"] == "-2" -> "Paused"

                    // Also when another one is loaded at the moment.
                    else -> "Downloading"
                },
            )
            put("filename", name.replace(Regex("[/:\"]"), "_").takeBytes(246))
            if (link != null) {
                put("mb", "0.00")
                put("mbleft", "0.00")
            }
        }
        return """{"status":true,"nzo_ids":["$id"]}"""
    }

    private fun showSettings(
        section: String,
        keyword: String?,
    ): String {
        val content = when (section) {
            "misc" -> JsonObject(settings.filterKeys { keyword == null || it == keyword }.mapValues { JsonPrimitive(it.value) }).toString()

            // It leaves out what is empty.
            "sorters" -> if (sorters == "[]") return """{"config":{}}""" else sorters

            else -> buildJsonArray {
                categories.forEach { (name, folder) ->
                    addJsonObject {
                        put("name", name)
                        put("dir", folder)
                    }
                }
            }.toString()
        }
        return """{"config":{"$section":$content}}"""
    }
}

internal fun newsServer(
    isActive: Boolean = true,
    connections: Int = 8,
): JsonObject =
    buildJsonObject {
        put("servername", "news.test")
        put("serveractive", isActive)
        put("serveractiveconn", connections)
    }

private val FAILING = mapOf("status" to "Failed", "fail_message" to "Repairing failed, CANCELLED").toJson()
private val FAILED = mapOf(
    "status" to "Failed",
    "fail_message" to "Post-processing was aborted",
    "storage" to "/downloads/incomplete/Movie [anystream-1]",
).toJson()

private fun Map<String, String>.toJson() = mapValues { JsonPrimitive(it.value) }

private val JsonObject.id: String? get() = get("nzo_id")?.jsonPrimitive?.content

private val JsonObject.isProcessed: Boolean
    get() = get("storage")?.jsonPrimitive?.content.isNullOrEmpty() && get("report") != JsonPrimitive("future")

private fun String.takeBytes(limit: Int) = encodeToByteArray().take(limit).toByteArray().decodeToString()

internal fun slot(
    id: String,
    build: JsonObjectBuilder.() -> Unit,
): JsonObject =
    buildJsonObject {
        put("nzo_id", id)
        put("mb", "100.00")
        put("mbleft", "100.00")
        put("timeleft", "0:00:00")
        put("time_added", 1_766_830_000)
        build()
    }

internal fun sabnzbdClient(
    server: FakeSabnzbd,
    key: String? = SABNZBD_KEY,
    folder: String? = null,
    category: String = "anystream",
) = SabnzbdDownloadClient(
    DownloadClientConfig("client", "SABnzbd", "http://sabnzbd.test:8080", null, key, category, folder),
    server.engine,
    LoginGuard(),
    lookupWait = 1.milliseconds,
)
