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
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.request.HttpRequestData
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

private const val MOVIES = """{"ratingKey":"10","type":"movie","title":"Memento","duration":6780000,"viewCount":2,
"lastViewedAt":1700000000,"userRating":8.0,"Guid":[{"id":"imdb://tt0209144"},{"id":"tmdb://77"},{"id":"tvdb://1"}],
"Media":[{"Part":[{"file":"/movies/Memento (2000)/Memento.mkv"}]}]},
{"ratingKey":11,"type":"movie","title":"Old","viewOffset":60000,"duration":120000,
"guid":"com.plexapp.agents.themoviedb://12?lang=en"},
{"ratingKey":"12","type":"movie","title":"Unwatched"},
{"ratingKey":"13","type":"movie","title":"Broken","viewOffset":60000,"duration":0}"""

private const val EPISODE = """{"ratingKey":"22","type":"episode","title":"Secrets","grandparentRatingKey":"20",
"grandparentTitle":"Dark","parentIndex":1,"index":1,"viewCount":1}"""

class PlexServerTest :
    FunSpec({
        fun container(content: String) = """{"MediaContainer":{$content}}"""

        fun answer(request: HttpRequestData): String? =
            when (request.url.encodedPath.removePrefix("/base")) {
                "/" -> {
                    container(""""machineIdentifier":"abc","friendlyName":"Home","version":"1.40"""")
                }

                "/accounts" -> {
                    container(""""Account":[{"id":0,"name":""},{"id":1,"name":"Owner"},{"id":5,"name":"Kid"}]""")
                }

                "/library/sections/all" -> {
                    container(
                        """"Directory":[{"key":"1","type":"movie","title":"Movies"},{"key":"2","type":"show","title":"Shows"},
                            {"key":"3","type":"artist","title":"Music"}]""",
                    )
                }

                "/library/sections/1/all" -> {
                    container(""""Metadata":[$MOVIES]""")
                }

                "/library/sections/2/all" -> {
                    if (request.url.parameters["type"] == "2") {
                        container(""""Metadata":[{"ratingKey":"20","type":"show","title":"Dark","Guid":[{"id":"tmdb://70523"}]}]""")
                    } else {
                        container(""""Metadata":[$EPISODE]""")
                    }
                }

                "/status/sessions/history/all" -> {
                    // Two pages of one play each.
                    val play = if (request.headers["X-Plex-Container-Start"] == "0") {
                        """{"ratingKey":"10","type":"movie","title":"Memento","viewedAt":1700000500}"""
                    } else {
                        """{"ratingKey":"10","type":"movie","title":"Memento","viewedAt":1600000000}"""
                    }
                    container(""""totalSize":2,"Metadata":[$play]""")
                }

                "/playlists" -> {
                    container(""""Metadata":[{"ratingKey":"90","type":"playlist","title":"Evening"}]""")
                }

                "/playlists/90/items" -> {
                    container(
                        """"Metadata":[$EPISODE,{"ratingKey":"10","type":"movie","title":"Memento"},
                            {"type":"clip","title":"Trailer"}]""",
                    )
                }

                else -> {
                    null
                }
            }

        test("the users and libraries of the owner's server are found") {
            val connected = PlexServer(FakeMediaServer(::answer).connect()).connect()
            connected.id shouldBe "abc"
            connected.view.run {
                name shouldBe "Home"
                version shouldBe "1.40"
                users.map { Triple(it.id, it.name, it.hasEverything) } shouldBe
                    listOf(Triple("1", "Owner", true), Triple("5", "Kid", false))
                libraries.map { it.name to it.isSupported } shouldBe listOf("Movies" to true, "Shows" to true, "Music" to false)
            }
        }

        test("a token that can't list users belongs to one") {
            val server = FakeMediaServer { request -> answer(request).takeIf { !request.url.encodedPath.endsWith("/accounts") } }
            PlexServer(server.connect())
                .connect()
                .view.users
                .map { it.id } shouldBe listOf("1")
        }

        test("the owner has states, ratings and positions") {
            val states = PlexServer(FakeMediaServer(::answer).connect()).findStates("1") { _, _ -> }.associateBy { it.title.name }
            states.keys shouldBe setOf("Memento", "Old", "Broken", "Secrets")
            states.getValue("Memento").run {
                isWatched shouldBe true
                changedAt shouldBe Instant.fromEpochSeconds(1_700_000_000)
                position.shouldBeNull()
                rating shouldBe 8.0
                (title as RemoteMovie).run {
                    ids.tmdb shouldBe 77
                    ids.imdb shouldBe "tt0209144"
                    path shouldBe "/movies/Memento (2000)/Memento.mkv"
                }
            }
            states.getValue("Old").run {
                isWatched shouldBe false
                position shouldBe 60_000.milliseconds
                changedAt.shouldBeNull()
                (title as RemoteMovie).ids.tmdb shouldBe 12
            }
            states.getValue("Broken").runtime.shouldBeNull()
            (states.getValue("Secrets").title as RemoteEpisode).run {
                show.ids.tmdb shouldBe 70523
                season shouldBe 1
                numbers shouldBe 1..1
            }
        }

        test("others have the last time of their history, and the titles are read once") {
            val fake = FakeMediaServer(::answer)
            val server = PlexServer(fake.connect())
            server.findStates("1") { _, _ -> }
            val state = server.findStates("5") { _, _ -> }.single()
            state.isWatched shouldBe true
            state.changedAt shouldBe Instant.fromEpochSeconds(1_700_000_500)
            (state.title as RemoteMovie).ids.tmdb shouldBe 77
            fake.requests.count { it.url.encodedPath.endsWith("/sections/1/all") } shouldBe 1
            fake.requests
                .last()
                .url.parameters["accountID"] shouldBe "5"
            server.findPlaylists("5").shouldBeEmpty()
        }

        test("playlists keep their order") {
            val fake = FakeMediaServer(::answer)
            val playlist = PlexServer(fake.connect()).findPlaylists("1").single()
            playlist.name shouldBe "Evening"
            playlist.titles.map { it.name } shouldBe listOf("Secrets", "Memento")
            fake.requests
                .first { it.url.encodedPath.endsWith("/playlists") }
                .url.parameters["smart"] shouldBe "0"
        }
    })
