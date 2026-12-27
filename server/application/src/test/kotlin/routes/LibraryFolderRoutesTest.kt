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

import anystream.commands.CommandAcceptance
import anystream.commands.JobId
import anystream.data.UserSession
import anystream.json
import anystream.library.LibraryCoordinator
import anystream.models.LibraryId
import anystream.models.Permission
import anystream.models.UserId
import anystream.util.CHANGES
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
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
import io.mockk.coVerify
import io.mockk.mockk
import org.drewcarlson.ktor.permissions.PermissionAuthorization
import kotlin.io.path.createTempDirectory
import kotlin.io.path.createTempFile

class LibraryFolderRoutesTest :
    FunSpec({
        test("only folders that the server has are added") {
            val coordinator = mockk<LibraryCoordinator>()
            coEvery { coordinator.addLibraryRoot(any(), any(), any()) } returns CommandAcceptance.Accepted(JobId(1))
            val folder = createTempDirectory("library").toFile()
            val file = createTempFile("library").toFile()
            testApplication {
                application {
                    install(ContentNegotiation) { json(json) }
                    install(Authentication) {
                        listOf(null, CHANGES).forEach { name ->
                            bearer(name) { authenticate { UserSession(UserId(it.token), setOf(Permission.ManageCollection)) } }
                        }
                    }
                    install(PermissionAuthorization) {
                        global(Permission.Global)
                        extract { (it as UserSession).permissions }
                    }
                    val routes = LibraryRoutes(mockk(), coordinator, mockk(), mockk(), mockk(), mockk())
                    routing { routes.init(this) }
                }

                suspend fun add(path: String): HttpResponse =
                    client.put("/library/movies") {
                        bearerAuth("manager")
                        contentType(ContentType.Application.Json)
                        setBody("""{"path":"$path"}""")
                    }
                listOf("${folder.path}/missing", file.path, " ").forEach { path ->
                    add(path).run {
                        status shouldBe HttpStatusCode.UnprocessableEntity
                        bodyAsText() shouldBe "This folder doesn't exist on the server."
                    }
                }
                coVerify(exactly = 0) { coordinator.addLibraryRoot(any(), any(), any()) }
                add(folder.path).status shouldBe HttpStatusCode.OK
                coVerify(exactly = 1) { coordinator.addLibraryRoot(LibraryId("movies"), folder.path, UserId("manager")) }
            }
            folder.delete()
            file.delete()
        }
    })
