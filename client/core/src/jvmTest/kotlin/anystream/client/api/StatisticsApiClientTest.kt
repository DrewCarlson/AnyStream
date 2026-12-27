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
package anystream.client.api

import anystream.client.json
import anystream.models.LibraryId
import anystream.models.MetadataId
import anystream.models.PlaybackSessionId
import anystream.models.UserId
import anystream.models.api.SessionCommand
import anystream.models.api.SessionGraph
import anystream.models.api.StatsAmount
import anystream.models.api.StatsBucket
import anystream.models.api.StatsHours
import anystream.models.api.StatsKind
import anystream.models.api.StatsMeasure
import anystream.models.api.StatsMethod
import anystream.models.api.StatsOptions
import anystream.models.api.StatsPlay
import anystream.models.api.StatsQuery
import anystream.models.api.StatsReason
import anystream.models.api.StatsTitleSort
import anystream.models.api.StatsUnit
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.http.Url
import io.ktor.http.content.TextContent
import kotlinx.datetime.LocalDate
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class StatisticsApiClientTest :
    FunSpec({
        test("queries are sent with everything that they limit") {
            val urls = mutableListOf<Url>()
            val (core) = fakeCore { request ->
                urls += request.url
                respondJson("{}")
            }
            val client = StatisticsApiClient(core)
            client.getTitles(StatsQuery("Europe/Berlin"), StatsTitleSort.LATEST)
            client.server.getPlayback(
                StatsQuery(
                    zone = "Europe/Berlin",
                    from = LocalDate(2026, 1, 1),
                    to = LocalDate(2026, 1, 31),
                    userId = UserId("user"),
                    kind = StatsKind.SHOWS,
                    libraryId = LibraryId("library"),
                    device = "Anna's TV & more",
                    genre = "Sci-Fi",
                    hours = StatsHours(7, 20, 2),
                    method = StatsMethod.TRANSCODE,
                    reason = StatsReason.VIDEO,
                    isRemote = false,
                    measure = StatsMeasure.PLAYS,
                    compares = true,
                    unit = StatsUnit.QUARTER,
                ),
            )
            urls[0].encodedPath shouldBe "/api/statistics/titles"
            urls[0].parameters.entries().associate { it.key to it.value.single() } shouldBe
                mapOf("zone" to "Europe/Berlin", "measure" to "TIME", "sort" to "LATEST")
            urls[1].encodedPath shouldBe "/api/admin/statistics/playback"
            urls[1].parameters.entries().associate { it.key to it.value.single() } shouldBe mapOf(
                "zone" to "Europe/Berlin",
                "from" to "2026-01-01",
                "to" to "2026-01-31",
                "user" to "user",
                "kind" to "SHOWS",
                "library" to "library",
                "device" to "Anna's TV & more",
                "genre" to "Sci-Fi",
                "weekday" to "7",
                "hour" to "20",
                "hours" to "2",
                "method" to "TRANSCODE",
                "reason" to "VIDEO",
                "remote" to "false",
                "measure" to "PLAYS",
                "compare" to "true",
                "unit" to "QUARTER",
            )
        }

        test("what only newer servers know is left out") {
            val day = LocalDate(2026, 1, 1)
            val bucket = StatsBucket(day, day, mapOf(StatsKind.SHOWS to StatsAmount(1.minutes, 1, 1), StatsKind.MOVIES to StatsAmount()))
            json.decodeFromString<StatsBucket>(json.encodeToString(bucket)) shouldBe bucket
            json.decodeFromString<StatsBucket>(json.encodeToString(bucket).replace("MOVIES", "GAMES")).amounts.keys shouldBe
                setOf(StatsKind.SHOWS)
            val options = StatsOptions(kinds = listOf(StatsKind.MUSIC, StatsKind.SHOWS))
            json.decodeFromString<StatsOptions>(json.encodeToString(options).replace("MUSIC", "GAMES")).kinds shouldBe
                listOf(StatsKind.SHOWS)
            val play = StatsPlay(
                id = "h1",
                kind = StatsKind.MOVIES,
                title = "Movie",
                titleId = MetadataId("movie"),
                startedAt = Instant.fromEpochSeconds(0),
                endedAt = Instant.fromEpochSeconds(60),
                played = 1.minutes,
                method = StatsMethod.STREAM,
                reasons = setOf(StatsReason.FORMAT, StatsReason.PLAYER),
            )
            val text = json.encodeToString(play)
            json.decodeFromString<StatsPlay>(text) shouldBe play
            json.decodeFromString<StatsPlay>(
                text.replace("STREAM", "HOLOGRAM").replace("FORMAT", "MOON").replace("MOVIES", "GAMES"),
            ) shouldBe
                play.copy(kind = null, method = null, reasons = setOf(StatsReason.PLAYER))
        }

        test("streams are controlled with commands") {
            val bodies = mutableListOf<String>()
            val urls = mutableListOf<Url>()
            val (core) = fakeCore { request ->
                urls += request.url
                (request.body as? TextContent)?.let { bodies += it.text }
                respondJson("""{"interval":"PT5S","bandwidth":[8000,0],"speed":[1.5,null]}""")
            }
            val client = AdminApiClient(core, NotificationsClient(core))
            val id = PlaybackSessionId("session")
            client.controlSession(id, SessionCommand.Pause)
            client.controlSession(id, SessionCommand.Message("Dinner"))
            bodies shouldBe listOf("""{"type":"pause"}""", """{"type":"message","text":"Dinner"}""")
            client.getSessionGraph(id) shouldBe SessionGraph(5.seconds, listOf(8000, 0), listOf(1.5f, null))
            StreamApiClient(core).stopStreamSession(id, "Good night & bye") shouldBe true
            urls.last().parameters["message"] shouldBe "Good night & bye"
        }
    })
