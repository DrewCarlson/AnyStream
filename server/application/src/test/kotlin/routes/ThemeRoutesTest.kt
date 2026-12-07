/*
 * AnyStream
 * Copyright (C) 2022 AnyStream Maintainers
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
import anystream.db.TestLibrary
import anystream.db.UserAccessDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.models.MediaKind
import anystream.models.Permission
import anystream.models.UserId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.bearer
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import org.drewcarlson.ktor.permissions.PermissionAuthorization
import java.nio.file.FileSystems
import kotlin.io.path.createTempFile
import kotlin.io.path.deleteIfExists
import kotlin.io.path.writeText

class ThemeRoutesTest :
    FunSpec({
        val db by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val library by bindForTest({ TestLibrary(db) })

        /** The token of a request is the id of its user, "stranger" may not view the collection. */
        fun withServer(block: suspend HttpClient.() -> Unit) =
            testApplication {
                application {
                    install(Authentication) {
                        bearer {
                            authenticate {
                                val permissions = if (it.token == "stranger") emptySet() else setOf(Permission.ViewCollection)
                                UserSession(UserId(it.token), permissions)
                            }
                        }
                    }
                    install(PermissionAuthorization) {
                        global(Permission.Global)
                        extract { (it as UserSession).permissions }
                    }
                    routing { ThemeRoutes(libraryDao, UserAccessDao(db), FileSystems.getDefault()).init(this) }
                }
                client.block()
            }

        test("the music of a title is sent, as long as its file exists") {
            val file = createTempFile(suffix = ".mp3")
            try {
                file.writeText("music")
                val root = library.addDirectory(MediaKind.MOVIE)
                val folder = libraryDao.insertDirectory(root.id, root.libraryId, "${root.filePath}/Movie")
                library.addFile(library.addMovie("movie", hasFile = false), directory = folder)
                libraryDao.saveTheme(folder.id, file.toString())
                library.addUser("user")

                withServer {
                    suspend fun getTheme(
                        title: String,
                        user: String = "user",
                    ) = get("/media/$title/theme") { bearerAuth(user) }

                    val response = getTheme("movie")
                    response.bodyAsText() shouldBe "music"
                    response.contentType()?.contentType shouldBe "audio"
                    getTheme("other").status shouldBe HttpStatusCode.NotFound
                    getTheme("movie", user = "stranger").status shouldBe HttpStatusCode.Forbidden

                    file.deleteIfExists()
                    getTheme("movie").status shouldBe HttpStatusCode.NotFound
                }
            } finally {
                file.deleteIfExists()
            }
        }
    })
