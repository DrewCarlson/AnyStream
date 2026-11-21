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
package anystream.client.api

import anystream.client.AnyStreamClientException
import anystream.models.UpdateUserError
import anystream.models.UserId
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.cancel

class UpdateUserTest :
    FunSpec({
        test("the reason of a refused password is returned") {
            val (core, engine) = fakeCore { request ->
                request.url.encodedPath shouldBe "/api/users/6b2d8f0dc5f6d01a76242a28"
                val body = request.body.toByteArray().decodeToString()
                when {
                    "wrong" in body -> respondJson("""{"passwordError":"INCORRECT"}""", HttpStatusCode.UnprocessableEntity)
                    "broken" in body -> respondError(HttpStatusCode.InternalServerError)
                    else -> respond("")
                }
            }
            val users = UserApiClient(core)
            val userId = UserId("6b2d8f0dc5f6d01a76242a28")

            users.updateUser(userId, "Name", "password", "current") shouldBe null
            users.updateUser(userId, "Name", "password", "wrong") shouldBe
                UpdateUserError(UpdateUserError.PasswordError.INCORRECT)
            shouldThrow<AnyStreamClientException> { users.updateUser(userId, "Name", "password", "broken") }

            core.scope.cancel()
            engine.close()
        }
    })
