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

import io.ktor.client.request.HttpRequestData
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** The numbers of its events. 3 is an imported file and 1 a download, like in Radarr. */
internal const val SHOW_FILE_DELETED = 5

private val FIRST_DAY = LocalDate(2010, 1, 1)
private const val DAYS_OF_SEASON = 400
private const val LETTERS = 26

/** Another one for each episode, and none that only says a number. */
internal fun titleOf(
    season: Int,
    number: Int,
): String = "Tale" + listOf(season, number / LETTERS / LETTERS, number / LETTERS, number).joinToString("") { "${'a' + it % LETTERS}" }

/** Far enough apart that a day more or less is no other episode. */
internal fun dateOf(
    season: Int,
    number: Int,
): LocalDate = FIRST_DAY.plus(season * DAYS_OF_SEASON + number * 3, DateTimeUnit.DAY)

internal data class FakeEpisode(
    val season: Int,
    val number: Int,
    val isMonitored: Boolean = true,
    val fileId: Int? = null,
    val title: String = titleOf(season, number),
    val airsOn: LocalDate? = dateOf(season, number),
)

/** [count] episodes of a season. */
internal fun season(
    season: Int,
    count: Int,
    isMonitored: Boolean = true,
): List<FakeEpisode> = (1..count).map { FakeEpisode(season, it, isMonitored) }

/** @property tmdbId the same as the [tvdbId], unless a test needs another one. */
internal data class FakeShow(
    val tvdbId: Int,
    val title: String,
    val episodes: List<FakeEpisode> = emptyList(),
    val files: List<FakeFile> = emptyList(),
    val tmdbId: Int = tvdbId,
    val imdbId: String? = null,
    val id: Int = tvdbId + 2000,
    val isMonitored: Boolean = true,
    val profileId: Int = 1,
    val path: String = "/tv/$title",
    val type: String = "standard",
    val monitorsNew: String? = "all",
    /** Those that aren't in it are on. */
    val seasons: Map<Int, Boolean> = emptyMap(),
    /** Sonarr leaves them out for shows without episodes. */
    val hasStatistics: Boolean = true,
) {
    fun idOf(
        season: Int,
        number: Int,
    ): Int = id * 10_000 + season * 1_000 + number

    /** Changes one episode. */
    fun change(
        season: Int,
        number: Int,
        change: (FakeEpisode) -> FakeEpisode,
    ) = copy(episodes = episodes.map { if (it.season == season && it.number == number) change(it) else it })
}

internal class FakeShowEvent(
    val type: Int,
    val episodeId: Int,
    val sourceTitle: String = "",
    val downloadId: String? = null,
    val fileId: Int? = null,
    val reason: String? = null,
    val date: String = "2026-01-01T10:00:00Z",
)

internal class FakeSonarr :
    FakeProgram(
        host = "sonarr.test",
        key = SONARR_KEY,
        paths = setOf(
            "system/status",
            "series",
            "episode",
            "episodefile",
            "qualityprofile",
            "releaseprofile",
            "delayprofile",
            "config/naming",
            "rootfolder",
            "downloadclient",
            "indexer",
            "blocklist",
            "history",
            "queue/status",
        ).mapTo(mutableSetOf()) { "/api/v3/$it" },
    ) {
    var version = "4.0.20.3014"
    var shows: List<FakeShow> = emptyList()

    /** The allowed qualities of the profiles, the worst first. */
    val profiles = mutableMapOf(1 to listOf(9, 3, 7))
    var events: List<FakeShowEvent> = emptyList()

    /** The ids of the entries with those of the shows. */
    var blocked: List<Pair<Int, Int>> = emptyList()
    var filePattern = "{Series Title} - S{season:00}E{episode:00} - {Episode Title} {Quality Full}"
    var hasPackGoal = false

    /** Versions without a goal only have the time. */
    var packSeedMinutes: Int? = null

    /** Replaces the answer to one path. */
    val answers = mutableMapOf<String, String>()

    override fun find(
        path: String,
        request: HttpRequestData,
    ): String? {
        val name = path.removePrefix("/api/v3/")
        answers[name]?.let { return it }
        val parameters = request.url.parameters
        val asked = shows.find { "${it.id}" == parameters["seriesId"] }
        val answer: JsonElement? = when (name) {
            "system/status" -> {
                buildJsonObject {
                    put("appName", "Sonarr")
                    put("instanceName", "Shows")
                    put("version", version)
                }
            }

            "series" -> {
                JsonArray(shows.map { it.toJson() })
            }

            "episode" -> {
                asked?.let { show -> JsonArray(show.episodes.map { show.toJson(it) }) }
            }

            "episodefile" -> {
                asked?.let { show -> JsonArray(show.files.map { show.toJson(it) }) }
            }

            "qualityprofile" -> {
                JsonArray(profiles.map { (id, qualities) -> createProfile(id, qualities, formats = emptyList(), hasLanguage = false) })
            }

            "releaseprofile" -> {
                buildJsonArray { }
            }

            "delayprofile" -> {
                buildJsonArray {
                    addJsonObject {
                        put("preferredProtocol", "torrent")
                        put("torrentDelay", 60)
                        put("order", 2147483647)
                        putJsonArray("tags") { }
                    }
                }
            }

            "config/naming" -> {
                buildJsonObject {
                    put("renameEpisodes", true)
                    put("standardEpisodeFormat", filePattern)
                    put("dailyEpisodeFormat", "{Series Title} - {Air-Date} - {Episode Title} {Quality Full}")
                    put("animeEpisodeFormat", "{Series Title} - S{season:00}E{episode:00} - {Episode Title} {Quality Full}")
                    put("seriesFolderFormat", "{Series Title}")
                    put("seasonFolderFormat", "Season {season}")
                    put("specialsFolderFormat", "Specials")
                    put("multiEpisodeStyle", 5)
                    put("colonReplacementFormat", 1)
                }
            }

            "rootfolder" -> {
                buildJsonArray { addJsonObject { put("path", "/tv") } }
            }

            "downloadclient" -> {
                buildJsonArray { addClient("tvCategory" to "sonarr") }
            }

            "indexer" -> {
                buildJsonArray {
                    addSite(1, "Nyaa.si", put = { put("enableRss", true) }) {
                        field("baseUrl", JsonPrimitive("https://nyaa.si"))
                        field("cookie", JsonPrimitive("site-cookie"))
                        if (hasPackGoal) {
                            field("seedCriteria.seasonPackSeedGoal", JsonPrimitive(1))
                            field("seedCriteria.seasonPackSeedRatio", JsonPrimitive(2.5))
                            field("seedCriteria.seasonPackSeedTime", JsonPrimitive(900))
                        }
                        packSeedMinutes?.let { field("seedCriteria.seasonPackSeedTime", JsonPrimitive(it)) }
                    }
                }
            }

            "blocklist" -> {
                page(request, blocked) { (id, showId) ->
                    put("id", id)
                    put("seriesId", showId)
                    put("sourceTitle", "Blocked.$id.S01E01.1080p.WEB-DL.x264-GROUP")
                    put("date", "2026-01-01T10:00:00Z")
                    put("protocol", "torrent")
                    put("message", "It has a site-passkey")
                }
            }

            "history" -> {
                page(request, events.filter { "${it.type}" == parameters["eventType"] }) { event ->
                    put("episodeId", event.episodeId)
                    put("sourceTitle", event.sourceTitle)
                    put("date", event.date)
                    put("downloadId", event.downloadId)
                    putJsonObject("data") {
                        event.fileId?.let { put("fileId", "$it") }
                        event.reason?.let { put("reason", it) }
                        put("downloadUrl", "https://site.test/get?passkey=site-passkey")
                        put("guid", "site-passkey")
                        put("nzbInfoUrl", "https://site.test/info?apikey=site-passkey")
                    }
                }
            }

            "queue/status" -> {
                buildJsonObject { put("totalCount", 3) }
            }

            else -> {
                null
            }
        }
        return answer?.toString()
    }

    private fun FakeShow.toJson(): JsonObject =
        buildJsonObject {
            put("id", id)
            put("title", title)
            put("year", 2010)
            put("path", path)
            put("qualityProfileId", profileId)
            put("seriesType", type)
            put("monitored", isMonitored)
            monitorsNew?.let { put("monitorNewItems", it) }
            put("tvdbId", tvdbId)
            put("tmdbId", tmdbId)
            imdbId?.let { put("imdbId", it) }
            putJsonObject("originalLanguage") {
                put("id", 1)
                put("name", "English")
            }
            putJsonArray("seasons") {
                (episodes.map { it.season } + seasons.keys).distinct().sorted().forEach { season ->
                    addJsonObject {
                        put("seasonNumber", season)
                        put("monitored", seasons[season] ?: true)
                    }
                }
            }
            if (hasStatistics) {
                putJsonObject("statistics") {
                    put("episodeFileCount", files.size)
                    put("episodeCount", episodes.count { it.isMonitored || it.fileId != null })
                }
            }
            put("overview", "Something about it.")
        }

    private fun FakeShow.toJson(episode: FakeEpisode): JsonObject =
        buildJsonObject {
            put("id", idOf(episode.season, episode.number))
            put("seriesId", id)
            put("seasonNumber", episode.season)
            put("episodeNumber", episode.number)
            put("title", episode.title)
            episode.airsOn?.let { put("airDate", "$it") }
            put("episodeFileId", episode.fileId ?: 0)
            put("hasFile", episode.fileId != null)
            put("monitored", episode.isMonitored)
        }

    private fun FakeShow.toJson(file: FakeFile): JsonObject =
        buildJsonObject {
            put("id", file.id)
            put("seriesId", id)
            put("path", file.path)
            put("relativePath", file.path.removePrefix("$path/"))
            put("size", file.size)
            put("dateAdded", "2026-01-01T10:00:05Z")
            put("sceneName", file.sceneName)
            putQuality(file.quality)
        }
}
