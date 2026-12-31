/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.util

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.config.MapApplicationConfig
import io.ktor.server.plugins.NotFoundException
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication

class NeutralErrorsTest :
    FunSpec({
        test("an unexpected error says nothing about its cause, others are answered as before") {
            testApplication {
                environment { config = MapApplicationConfig("ktor.test.throwOnException" to "false") }
                application {
                    install(NeutralErrors)
                    routing {
                        get("/broken") { error("insert into user (password) values (?)") }
                        get("/missing") { throw NotFoundException("Nothing here") }
                        get("/fine") { call.respondText("Fine") }
                    }
                }
                client.get("/broken").run {
                    status shouldBe HttpStatusCode.InternalServerError
                    bodyAsText() shouldBe SERVER_ERROR
                }
                client.get("/missing").status shouldBe HttpStatusCode.NotFound
                client.get("/fine").bodyAsText() shouldBe "Fine"
            }
        }
    })
