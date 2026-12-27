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
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.milliseconds

internal const val SABNZBD_KEY = "hidden-sabnzbd-key"
internal const val SABNZBD_NZB_KEY = "hidden-nzb-key"

/** The API of SABnzbd as it's documented, with the numbers as texts that it sends in many places. */
internal class FakeSabnzbd(
    private val version: String = "4.5.1",
) {
    val queue = CopyOnWriteArrayList<JsonObject>()
    val history = CopyOnWriteArrayList<JsonObject>()
    val archive = CopyOnWriteArrayList<JsonObject>()
    val categories = linkedMapOf("*" to "", "movies" to "Movies")
    val settings = mutableMapOf<String, String>("enable_unrar" to "1", "history_retention_option" to "all", "no_dupes" to "0")
    val requests = CopyOnWriteArrayList<Map<String, String>>()
    var sorters = "[]"
    var warnings = "[]"
    var completeFolder = "/downloads/complete"
    var isLocked = false
    var acceptsJobs = true
    private var lastJob = 0

    /** How often the history is asked before a job has really stopped. */
    var stopsAfter = 2
    private val stopping = mutableMapOf<String, Int>()

    /** Without those that only read something. */
    val changes: List<Map<String, String>>
        get() = requests.map { it - "apikey" - "output" }.filter { "value" in it && it["mode"] != "get_files" }

    val engine = MockEngine { request ->
        val query = request.url.parameters
            .entries()
            .associate { it.key to it.value.last() }
        val parameters = query + request.readForm()
        requests += parameters
        val key = query["apikey"]
        val isAdding = parameters["mode"] == "addfile" || parameters["mode"] == "addurl"
        respond(
            when {
                parameters["mode"] == "version" -> """{"version":"$version"}"""
                key == null -> error("API Key Required")
                key != SABNZBD_KEY && !(key == SABNZBD_NZB_KEY && isAdding) -> error("API Key Incorrect")
                else -> answer(parameters)
            },
            HttpStatusCode.OK,
        )
    }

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
                showSettings(parameters.getValue("section"))
            }

            "set_config" -> {
                if (isLocked) {
                    error("Configuration locked")
                } else {
                    categories[parameters.getValue("name").lowercase()] = parameters.getValue("dir")
                    """{"config":{}}"""
                }
            }

            "fullstatus" -> {
                """{"status":{"completedir":"${completeFolder.replace("\\", "\\\\")}"}}"""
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

            "cancel_pp" -> {
                stopping[parameters.getValue("value")] = stopsAfter
                """{"status":true,"nzo_ids":["${parameters["value"]}"]}"""
            }

            else -> {
                error("not implemented")
            }
        }

    private fun error(text: String) = """{"status":false,"error":"$text"}"""

    private fun List<JsonObject>.filterBy(
        parameters: Map<String, String>,
        category: String,
        name: String,
    ): JsonArray {
        fun JsonObject.value(key: String) = get(key)?.jsonPrimitive?.content.orEmpty()
        val start = parameters["start"]?.toInt() ?: 0
        return filter { parameters["cat"] == null || it.value(category) == parameters["cat"] }
            .filter { parameters["nzo_ids"] == null || it.value("nzo_id") in parameters.getValue("nzo_ids").split(",") }
            .filter { it.value(name).contains(parameters["search"].orEmpty(), ignoreCase = true) }
            .drop(start)
            .take(parameters["limit"]?.toInt() ?: 10)
            .let(::JsonArray)
    }

    private fun showQueue(parameters: Map<String, String>): String =
        buildJsonObject {
            put(
                "queue",
                buildJsonObject {
                    put("paused", false)
                    put("diskspace2", "161.5")
                    put("kbpersec", "1296.00")
                    put("slots", queue.filterBy(parameters, "cat", "filename"))
                },
            )
        }.toString()

    private fun showHistory(parameters: Map<String, String>): String {
        stopping.replaceAll { _, left -> left - 1 }
        stopping.filterValues { it < 0 }.keys.forEach { id ->
            stopping -= id
            history.replaceAll { job -> if (job.id == id) JsonObject(job + FAILURE) else job }
        }
        val slots = (if (parameters["archive"] == "1") archive else history).filterBy(parameters, "category", "name")
        return """{"history":{"noofslots":${history.size},"slots":$slots}}"""
    }

    private fun changeQueue(parameters: Map<String, String>): String {
        if (parameters["name"] == "delete") queue.removeIf { it["nzo_id"] == JsonPrimitive(parameters["value"]) }
        return """{"status":true,"nzo_ids":["${parameters["value"]}"]}"""
    }

    private fun changeHistory(parameters: Map<String, String>): String {
        // It also answers like this when it ignores the request, as long as it works on the job.
        history.removeIf { it.id == parameters["value"] && it["status"] in ENDED }
        return """{"status":true}"""
    }

    private fun add(parameters: Map<String, String>): String {
        val link = parameters["name"]
        if (parameters["mode"] == "addurl" && link == null) return error("expects one parameter")
        if (!acceptsJobs) return """{"status":true,"nzo_ids":[]}"""
        val id = "SABnzbd_nzo_${++lastJob}"
        queue += slot(id) {
            put("cat", parameters["cat"])
            put(
                "status",
                if (link != null) {
                    "Grabbing"
                } else if (parameters["priority"] == "-2") {
                    "Paused"
                } else {
                    "Queued"
                },
            )
            put("filename", if (link != null) "Trying to fetch NZB from $link" else parameters["nzbname"])
        }
        return """{"status":true,"nzo_ids":["$id"]}"""
    }

    private fun showSettings(section: String): String {
        val content = when (section) {
            "misc" -> JsonObject(settings.mapValues { JsonPrimitive(it.value) }).toString()

            "sorters" -> sorters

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

private val ENDED = setOf(JsonPrimitive("Completed"), JsonPrimitive("Failed"))
private val FAILURE = mapOf("status" to JsonPrimitive("Failed"), "fail_message" to JsonPrimitive("Post-processing was aborted"))
private val JsonObject.id: String? get() = get("nzo_id")?.jsonPrimitive?.content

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
