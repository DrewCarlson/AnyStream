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
package anystream.routes

import anystream.data.UserSession
import anystream.db.MediaLinkDao
import anystream.db.MusicPreferencesDao
import anystream.db.TestLibrary
import anystream.db.UserAccessDao
import anystream.db.UserDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.createUserObject
import anystream.json
import anystream.models.ContentAccess
import anystream.models.LoudnessMode
import anystream.models.Lyrics
import anystream.models.LyricsLine
import anystream.models.MetadataId
import anystream.models.MusicPreferences
import anystream.models.Permission
import anystream.models.UserId
import anystream.service.stream.music.LyricsReader
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.bearer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.mockk.coEvery
import io.mockk.mockk
import org.drewcarlson.ktor.permissions.PermissionAuthorization
import java.nio.file.FileSystems
import kotlin.time.Duration.Companion.seconds

class MusicRoutesTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val lyrics = Lyrics(listOf(LyricsLine("One", 1.seconds)))

        /** The token of a request is the id of its user, "stranger" may not view the collection. */
        fun withServer(
            access: ContentAccess = ContentAccess.All,
            block: suspend HttpClient.() -> Unit,
        ) = testApplication {
            application {
                install(ContentNegotiation) { json(json) }
                install(Authentication) {
                    bearer {
                        authenticate {
                            UserSession(UserId(it.token), if (it.token == "stranger") emptySet() else setOf(Permission.ViewCollection))
                        }
                    }
                }
                install(PermissionAuthorization) {
                    global(Permission.Global)
                    extract { (it as UserSession).permissions }
                }
                val routes = MusicRoutes(
                    musicDao = mockk(),
                    userAccessDao = mockk<UserAccessDao> { coEvery { findAccess(any(), any()) } returns access },
                    mediaLinkDao = MediaLinkDao(db),
                    preferencesDao = MusicPreferencesDao(db),
                    lyricsReader = mockk<LyricsReader> { coEvery { read(any()) } returns lyrics },
                    fs = FileSystems.getDefault(),
                )
                routing { routes.init(this) }
            }
            client.block()
        }

        suspend fun link(title: String) = MediaLinkDao(db).findByMetadataId(MetadataId(title), ContentAccess.All).single().id

        test("the lyrics of a track are only for users who can see it") {
            library.addAlbum("album", minAge = 12)
            library.addMovie("movie")
            val path = "/music/tracks/${link("album-1")}/lyrics"
            withServer {
                json.decodeFromString<Lyrics>(get(path) { bearerAuth("user") }.bodyAsText()) shouldBe lyrics
                get(path) { bearerAuth("stranger") }.status shouldBe HttpStatusCode.Forbidden
                get("/music/tracks/${link("movie")}/lyrics") { bearerAuth("user") }.status shouldBe HttpStatusCode.NotFound
                get("/music/tracks/unknown/lyrics") { bearerAuth("user") }.status shouldBe HttpStatusCode.NotFound
            }
            withServer(ContentAccess(maxAge = 6)) { get(path) { bearerAuth("user") }.status shouldBe HttpStatusCode.NotFound }
        }

        test("users read and change their own preferences") {
            val (one, two) = List(2) { UserDao(db).insertUser(createUserObject(it), emptySet()).shouldNotBeNull().id }
            withServer {
                suspend fun change(body: String) =
                    put("/music/preferences") {
                        bearerAuth(one.value)
                        contentType(ContentType.Application.Json)
                        setBody(body)
                    }.status

                suspend fun read(user: UserId): MusicPreferences =
                    json.decodeFromString(get("/music/preferences") { bearerAuth(user.value) }.bodyAsText())

                val preferences = MusicPreferences(LoudnessMode.ALBUM, crossfade = 6.seconds)
                change(json.encodeToString(preferences)) shouldBe HttpStatusCode.OK
                read(one) shouldBe preferences
                read(two) shouldBe MusicPreferences()

                listOf(MusicPreferences(crossfade = 13.seconds), MusicPreferences(crossfade = (-1).seconds)).forEach {
                    change(json.encodeToString(it)) shouldBe HttpStatusCode.UnprocessableEntity
                }
                change("nonsense") shouldBe HttpStatusCode.UnprocessableEntity
                read(one) shouldBe preferences
            }
        }
    })
