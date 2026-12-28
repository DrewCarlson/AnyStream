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
package anystream.acquisition.migration

import anystream.models.ReleaseNumbering
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

private const val SECRET = "http://site.test/download?apikey=secret"

private class FakeSonarr : SonarrRequests {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }
    val requested = mutableListOf<String>()
    var shows = "[]"
    val episodes = mutableMapOf<Int, String>()
    val files = mutableMapOf<Int, String>()
    val events = mutableMapOf<Int, String>()

    override suspend fun <T> getList(
        source: SonarrSource,
        element: KSerializer<T>,
        limit: Int,
        parameters: Map<String, Any>,
    ): List<T> {
        requested += "$source $parameters"
        val show = parameters["seriesId"] as? Int
        val text = when (source) {
            SonarrSource.SHOWS -> shows
            SonarrSource.EPISODES -> episodes[show]
            SonarrSource.FILES -> files[show]
            SonarrSource.HISTORY -> error("Has pages")
        }
        return json.decodeFromString(ListSerializer(element), text ?: "[]").also { check(it.size <= limit) }
    }

    override suspend fun <T> forEachPage(
        source: SonarrSource,
        element: KSerializer<T>,
        limit: Int,
        parameters: Map<String, Any>,
        block: (records: List<T>, total: Int) -> Unit,
    ) {
        requested += "$source $parameters"
        val records = json.decodeFromString(ListSerializer(element), events[parameters["eventType"] as? Int] ?: "[]")
        for (page in records.chunked(2)) block(page, records.size)
    }
}

private fun event(
    episode: Int,
    date: String,
    data: String = "",
    title: String = "Show.S01E01.1080p.WEB-DL-GROUP",
    download: String? = null,
) = """{"id":1,"episodeId":$episode,"seriesId":1,"sourceTitle":"$title","date":"$date","eventType":"any",
    "downloadId":${download?.let { "\"$it\"" }},"data":{"downloadUrl":"$SECRET","guid":"$SECRET"${if (data.isEmpty()) "" else ","}$data}}"""

private fun file(
    id: Int,
    name: String,
) = """{"id":$id,"seriesId":1,"seasonNumber":1,"relativePath":"Season 1/$name","path":"/tv/Show/Season 1/$name","size":1000,
    "dateAdded":"2024-05-01T10:00:00Z","quality":{"quality":{"id":3,"name":"WEBDL-1080p","source":"web"},"revision":{"version":2}}}"""

private fun episode(
    id: Int,
    fileId: Int = 0,
) = """{"id":$id,"seriesId":1,"seasonNumber":1,"episodeNumber":$id,"title":"Part\u0000 $id","airDate":"2020-01-0$id",
    "episodeFileId":$fileId,"hasFile":${fileId > 0},"monitored":true}"""

private const val SHOW = """{"id":1,"title":"Show","year":2020,"path":"/tv/Show","qualityProfileId":4,"seriesType":"anime",
    "monitored":true,"monitorNewItems":"none","tvdbId":123,"imdbId":null,"seasons":[{"seasonNumber":1,"monitored":true}],
    "statistics":{"episodeFileCount":1}}"""

class SonarrReaderTest :
    FunSpec({
        val noProgress = { _: String, _: Int, _: Int? -> }

        test("shows are read with their episodes, and files only when there are some") {
            val sonarr = FakeSonarr().apply {
                shows = "[$SHOW,${SHOW.replace("\"id\":1", "\"id\":2").replace("anime", "daily")}]"
                episodes[1] = "[${episode(1, fileId = 7)},${episode(2)}]"
                files[1] = "[${file(7, "a.mkv")}]"
                episodes[2] = "[${episode(3)}]"
            }
            val reader = SonarrReader(sonarr)
            val shows = reader.findShows()
            shows.map { it.numbering } shouldContainExactly listOf(ReleaseNumbering.ABSOLUTE, ReleaseNumbering.DAILY)
            shows.first().run {
                tvdbId shouldBe 123
                tmdbId shouldBe 0
                imdbId.shouldBeNull()
                monitorsNewSeasons shouldBe false
            }
            val steps = mutableListOf<String>()
            val details = reader.readShows(shows) { step, done, total -> steps += "$step $done $total" }
            steps shouldContainExactly listOf("Reading episodes 0 2", "Reading episodes 1 2")
            details.first().run {
                episodes.map { it.title } shouldContainExactly listOf("Part 1", "Part 2")
                episodes.first().airsOn shouldBe LocalDate(2020, 1, 1)
                files
                    .single()
                    .quality
                    ?.revision
                    ?.version shouldBe 2
            }
            details.last().files.shouldBeEmpty()
            sonarr.requested shouldContainExactly listOf(
                "SHOWS {}",
                "EPISODES {seriesId=1}",
                "FILES {seriesId=1}",
                "EPISODES {seriesId=2}",
            )
        }

        suspend fun readHistory(
            events: Map<Int, List<String>>,
            fileName: String = "present.mkv",
        ): SonarrHistory {
            val sonarr = FakeSonarr().apply {
                shows = "[$SHOW]"
                episodes[1] = "[${episode(1, fileId = 7)},${episode(2)}]"
                files[1] = "[${file(7, fileName)}]"
                events.forEach { (type, all) -> this.events[type] = all.joinToString(",", "[", "]") }
            }
            val reader = SonarrReader(sonarr)
            return reader.readHistory(reader.readShows(reader.findShows(), noProgress), noProgress)
        }

        test("the names of a download belong to the file that came from it") {
            val history = readHistory(
                mapOf(
                    3 to listOf(
                        event(1, "2024-05-01T10:00:00Z", "\"fileId\":\"7\"", title = "imported", download = "A"),
                        event(1, "2024-04-01T10:00:00Z", "\"fileId\":\"6\"", title = "earlier", download = "B"),
                    ),
                    1 to listOf(
                        event(1, "2024-05-01T09:00:00Z", title = "grabbed", download = "A"),
                        event(1, "2024-04-01T09:00:00Z", title = "grabbed earlier", download = "B"),
                    ),
                ),
            )
            history.downloadNames shouldBe mapOf(7 to listOf("grabbed", "imported"))
            history.originalNames.shouldBeEmpty()
        }

        fun renamed(
            date: String,
            from: String,
            to: String,
        ) = event(1, date, "\"sourceRelativePath\":\"Season 1/$from\",\"relativePath\":\"Season 1/$to\"")

        test("the oldest name is found through all renamings of the present file") {
            val history = readHistory(
                mapOf(
                    6 to listOf(
                        renamed("2024-07-01T10:00:00Z", "b.mkv", "present.mkv"),
                        renamed("2024-06-01T10:00:00Z", "Show.S01E01.WEB-DL.mkv", "b.mkv"),
                        // An earlier file had the same path.
                        renamed("2023-06-01T10:00:00Z", "wrong.mkv", "Show.S01E01.WEB-DL.mkv"),
                    ),
                ),
            )
            history.originalNames shouldBe mapOf(7 to "Show.S01E01.WEB-DL.mkv")
        }

        test("only the newest event says whether an episode was deleted") {
            suspend fun findDeleted(vararg events: Pair<Int, String>) =
                readHistory(events.groupBy({ it.first }, { it.second })).deletedEpisodes

            fun deleted(
                date: String,
                reason: String,
                episode: Int = 2,
            ) = 5 to event(episode, date, "\"reason\":\"$reason\"")

            findDeleted(deleted("2024-05-01T10:00:00Z", "Manual")) shouldBe setOf(2)
            findDeleted(deleted("2024-05-01T10:00:00Z", "MissingFromDisk")) shouldBe setOf(2)
            findDeleted(deleted("2024-05-01T10:00:00Z", "Upgrade")).shouldBeEmpty()
            findDeleted(3 to event(2, "2024-06-01T10:00:00Z"), deleted("2024-05-01T10:00:00Z", "Manual")).shouldBeEmpty()
            // It has a file again.
            findDeleted(deleted("2024-05-01T10:00:00Z", "Manual", episode = 1)).shouldBeEmpty()
        }

        test("the names of a file are handed over in their order") {
            val sonarr = FakeSonarr().apply {
                shows = "[$SHOW]"
                episodes[1] = "[${episode(1, fileId = 7)}]"
                files[1] = "[${file(7, "a.mkv")}]"
            }
            val reader = SonarrReader(sonarr)
            val history = SonarrHistory(mapOf(7 to listOf("grabbed")), mapOf(7 to "original.mkv"), emptySet())
            val file = reader.findFiles(1).single()
            file.toInfo(history, listOf("Show")).run {
                sceneName.shouldBeNull()
                downloadNames shouldContainExactly listOf("grabbed")
                originalNames shouldContainExactly listOf("original.mkv")
                fileName shouldBe "a.mkv"
                titles shouldContainExactly listOf("Show")
            }
        }
    })
