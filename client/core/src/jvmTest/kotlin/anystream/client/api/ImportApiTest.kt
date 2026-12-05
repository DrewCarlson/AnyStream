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

import anystream.client.AnyStreamClientException
import anystream.client.json
import anystream.models.UserId
import anystream.models.api.ImportRequest
import anystream.models.api.ImportServerType
import anystream.models.api.ImportSource
import anystream.models.api.ImportStatus
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.cancel

class ImportApiTest :
    FunSpec({
        val source = ImportSource(ImportServerType.PLEX, "http://plex.test", "secret")

        suspend fun withApi(
            handler: MockRequestHandler,
            block: suspend (ImportApiClient) -> Unit,
        ) {
            val (core, engine) = fakeCore(handler = handler)
            try {
                block(ImportApiClient(core))
            } finally {
                core.scope.cancel()
                engine.close()
            }
        }

        test("there is no status before the first import") {
            withApi({ respond("", HttpStatusCode.NoContent) }) { it.getStatus().shouldBeNull() }
            val status = ImportStatus(isPreview = true, isRunning = true, step = "Connecting")
            withApi({ respondJson(json.encodeToString(status)) }) { it.getStatus() shouldBe status }
        }

        test("another import can be running") {
            val request = ImportRequest(source, mapOf("1" to UserId("user")), isPreview = false)
            withApi({ respond("", HttpStatusCode.Accepted) }) { it.start(request) shouldBe true }
            withApi({ respond("", HttpStatusCode.Conflict) }) { it.start(request) shouldBe false }
        }

        test("the reason of a failure is known") {
            withApi({ respond("The server refuses the token.", HttpStatusCode.UnprocessableEntity) }) { api ->
                shouldThrow<AnyStreamClientException> { api.connect(source) }.message shouldBe "The server refuses the token."
            }
        }
    })
