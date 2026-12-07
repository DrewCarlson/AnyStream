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
import anystream.db.LibraryDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.json
import anystream.library.LibraryCoordinator
import anystream.metadata.core.DatabaseSettingsLookup
import anystream.metadata.core.MetadataWriter
import anystream.metadata.core.RefreshCadence
import anystream.metadata.nfo.NfoMetadata
import anystream.models.MediaKind
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.api.LibraryNfoOptions
import io.kotest.core.spec.style.FunSpec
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
import io.mockk.coVerify
import io.mockk.mockk
import org.drewcarlson.ktor.permissions.PermissionAuthorization

class NfoRoutesTest :
    FunSpec({
        val db by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val coordinator by bindForTest({ mockk<LibraryCoordinator>(relaxed = true) })

        /** The token of a request is the id of its user, only "manager" may manage the collection. */
        fun withServer(block: suspend HttpClient.() -> Unit) =
            testApplication {
                application {
                    install(ContentNegotiation) { json(json) }
                    install(Authentication) {
                        bearer {
                            authenticate {
                                val permission = if (it.token == "manager") Permission.ManageCollection else Permission.ViewCollection
                                UserSession(UserId(it.token), setOf(permission))
                            }
                        }
                    }
                    install(PermissionAuthorization) {
                        global(Permission.Global)
                        extract { (it as UserSession).permissions }
                    }
                    val nfoMetadata = NfoMetadata(db, MetadataWriter(db, RefreshCadence(DatabaseSettingsLookup(db))))
                    routing { NfoRoutes(libraryDao, nfoMetadata, coordinator).init(this) }
                }
                client.block()
            }

        suspend fun HttpClient.set(
            path: String,
            body: String,
            user: String = "manager",
        ): HttpStatusCode =
            put(path) {
                bearerAuth(user)
                contentType(ContentType.Application.Json)
                setBody(body)
            }.status

        test("files are only written after a manager turned it on, which scans the library") {
            val library = libraryDao.insertLibrary(MediaKind.MOVIE).id
            val path = "/library/${library.value}/nfo"
            withServer {
                suspend fun options() = json.decodeFromString<LibraryNfoOptions>(get(path) { bearerAuth("manager") }.bodyAsText())

                options() shouldBe LibraryNfoOptions(writesFiles = false)
                repeat(2) { set(path, """{"writesFiles":true}""") shouldBe HttpStatusCode.NoContent }
                options() shouldBe LibraryNfoOptions(writesFiles = true)
                coVerify(exactly = 1) { coordinator.rescanLibrary(library, UserId("manager")) }

                set(path, "{}") shouldBe HttpStatusCode.UnprocessableEntity
                options() shouldBe LibraryNfoOptions(writesFiles = true)
                set(path, """{"writesFiles":false}""") shouldBe HttpStatusCode.NoContent
                options() shouldBe LibraryNfoOptions(writesFiles = false)
                coVerify(exactly = 1) { coordinator.rescanLibrary(library, UserId("manager")) }
            }
        }

        test("other users and unknown libraries are refused") {
            val path = "/library/${libraryDao.insertLibrary(MediaKind.MOVIE).id.value}/nfo"
            withServer {
                get(path).status shouldBe HttpStatusCode.Unauthorized
                get(path) { bearerAuth("user") }.status shouldBe HttpStatusCode.Forbidden
                set(path, """{"writesFiles":true}""", "user") shouldBe HttpStatusCode.Forbidden
                set("/library/unknown/nfo", """{"writesFiles":true}""") shouldBe HttpStatusCode.NotFound
            }
        }
    })
