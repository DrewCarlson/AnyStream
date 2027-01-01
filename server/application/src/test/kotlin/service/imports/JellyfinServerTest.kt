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
package anystream.service.imports

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.request.HttpRequestData
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private const val MOVIE = """{"Id":"m1","Name":"Memento","Type":"Movie","RunTimeTicks":60000000000,
"Path":"D:\\Movies\\Memento.mkv","ProviderIds":{"Tmdb":"77","Imdb":"tt0209144","Other":null},
"UserData":{"Played":true,"PlaybackPositionTicks":0,"LastPlayedDate":"2024-05-01T20:00:00.1234567Z","Rating":7}}"""

private const val EPISODE = """{"Id":"e1","Name":"Double","Type":"Episode","SeriesId":"s1","SeriesName":"Dark",
"ParentIndexNumber":1,"IndexNumber":1,"IndexNumberEnd":2,"RunTimeTicks":60000000000,
"UserData":{"Played":false,"PlaybackPositionTicks":6000000000,"LastPlayedDate":"0001-01-01T00:00:00.0000000Z"}}"""

private const val SHOW = """{"Id":"s1","Name":"Dark","Type":"Series","ProviderIds":{"Tmdb":"70523"}}"""

private const val PLAYLIST = """{"Id":"p1","Name":"Evening","Type":"Playlist","CanDelete":true}"""
private const val OTHERS_PLAYLIST = """{"Id":"p2","Name":"Of somebody else","Type":"Playlist","CanDelete":false}"""

class JellyfinServerTest :
    FunSpec({
        fun page(
            vararg items: String,
            total: Int = items.size,
        ) = """{"Items":[${items.joinToString(",")}],"TotalRecordCount":$total}"""

        fun answer(request: HttpRequestData): String? {
            val parameters = request.url.parameters
            return when (request.url.encodedPath.removePrefix("/base")) {
                "/System/Info" -> {
                    """{"Id":"jf","ServerName":"Living room","Version":"10.10.0"}"""
                }

                "/Users" -> {
                    """[{"Id":"u1","Name":"Ann"},{"Id":"u2","Name":"Ben"}]"""
                }

                "/Library/VirtualFolders" -> {
                    """[{"Name":"Movies","CollectionType":"movies"},{"Name":"Mixed"},{"Name":"Songs","CollectionType":"music"}]"""
                }

                "/Items" -> {
                    when {
                        parameters["ids"] != null -> page(SHOW)

                        parameters["isFavorite"] != null -> page(SHOW, MOVIE)

                        parameters["includeItemTypes"] == "Playlist" -> page(PLAYLIST, OTHERS_PLAYLIST)

                        parameters["filters"] == "IsResumable" -> page(EPISODE)

                        // Two pages with one item each.
                        parameters["startIndex"] == "0" -> page(MOVIE, total = 2)

                        else -> page(MOVIE.replace("m1", "m2"), total = 2)
                    }
                }

                "/Playlists/p1/Items" -> {
                    page(EPISODE, MOVIE, """{"Id":"a1","Name":"Song","Type":"Audio"}""")
                }

                else -> {
                    null
                }
            }
        }

        test("the users and libraries are found") {
            val connected = JellyfinServer(FakeMediaServer(::answer).connect()).connect()
            connected.id shouldBe "jf"
            connected.view.run {
                name shouldBe "Living room"
                users.map { it.id to it.name } shouldBe listOf("u1" to "Ann", "u2" to "Ben")
                libraries.map { it.name to it.isSupported } shouldBe listOf("Movies" to true, "Mixed" to true, "Songs" to false)
            }
        }

        test("watched and started titles of a user have ids, times and positions") {
            val fake = FakeMediaServer(::answer)
            val states = JellyfinServer(fake.connect()).findStates("u1") { _, _ -> }.associateBy { it.title.id }
            states.keys shouldBe setOf("m1", "m2", "e1")
            states.getValue("m1").run {
                isWatched shouldBe true
                changedAt shouldBe Instant.parse("2024-05-01T20:00:00.1234567Z")
                position.shouldBeNull()
                rating shouldBe 7.0
                (title as RemoteMovie).run { Triple(ids.tmdb, ids.imdb, path) } shouldBe
                    Triple(77, "tt0209144", "D:\\Movies\\Memento.mkv")
            }
            states.getValue("e1").run {
                isWatched shouldBe false
                changedAt.shouldBeNull()
                position shouldBe 10.minutes
                runtime shouldBe 100.minutes
                (title as RemoteEpisode).run { Triple(show.ids.tmdb, season, numbers) } shouldBe Triple(70523, 1, 1..2)
            }
            fake.requests.all { it.url.parameters["userId"] == "u1" } shouldBe true
        }

        test("all pages are read when the server doesn't tell how many there are") {
            fun movies(numbers: IntRange) =
                numbers.joinToString(",", prefix = """{"Items":[""", postfix = "]}") { """{"Id":"m$it","Name":"$it","Type":"Movie"}""" }

            suspend fun read(answer: (start: String?) -> String): Pair<List<String>, Int> {
                val fake = FakeMediaServer { answer(it.url.parameters["startIndex"]) }
                val titles = JellyfinServer(fake.connect()).findFavorites("u1")
                return titles.map { it.id } to fake.requests.size
            }
            val (all, requests) = read { start -> if (start == "0") movies(1..500) else movies(501..503) }
            all shouldBe (1..503).map { "m$it" }
            requests shouldBe 2
            read { movies(1..3) } shouldBe (listOf("m1", "m2", "m3") to 1)
            // One that ignores where the page starts.
            read { movies(1..500) } shouldBe ((1..500).map { "m$it" } to 2)
        }

        test("favorites and the own playlists are found in their order") {
            val server = JellyfinServer(FakeMediaServer(::answer).connect())
            server.findFavorites("u1").map { it.name } shouldBe listOf("Dark", "Memento")
            val playlist = server.findPlaylists("u1").single()
            playlist.name shouldBe "Evening"
            playlist.titles.map { it.name } shouldBe listOf("Double", "Memento")
        }
    })
