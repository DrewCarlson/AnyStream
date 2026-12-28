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
import anystream.models.AutomationMode
import anystream.models.ImportProgram
import anystream.models.ImportSourceId
import anystream.models.api.ConnectProgramBody
import anystream.models.api.HandOverBody
import anystream.models.api.ImportProgramBody
import anystream.models.api.PauseAutomationBody
import anystream.models.api.PreviewProgramBody
import anystream.models.api.ProgramPreviewGroup
import anystream.models.api.UpdateAutomationBody
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpStatusCode
import kotlin.time.Instant

class AutomationApiClientTest :
    FunSpec({
        val source = ImportSourceId("abc")

        test("automatic downloads are paused, resumed and changed") {
            val requests = mutableListOf<Pair<String, String>>()
            val (core, engine) = fakeCore { request ->
                requests += "${request.method.value} ${request.url.encodedPath}" to request.body.toByteArray().decodeToString()
                respondJson("""{"mode":"SUGGEST","missingCount":3}""")
            }
            val client = AutomationApiClient(core)
            val resumeAt = Instant.parse("2026-01-01T00:00:00Z")
            client.get().mode shouldBe AutomationMode.SUGGEST
            client.pause(resumeAt)
            client.resume()
            client.preview().missingCount shouldBe 3
            client.update(UpdateAutomationBody(AutomationMode.ON, includesMissing = true))
            requests.map { it.first } shouldBe listOf(
                "GET /api/automation",
                "POST /api/automation/pause",
                "POST /api/automation/resume",
                "GET /api/automation/preview",
                "PUT /api/automation",
            )
            json.decodeFromString<PauseAutomationBody>(requests[1].second).resumeAt shouldBe resumeAt
            json.decodeFromString<UpdateAutomationBody>(requests[4].second).includesMissing shouldBe true
            engine.close()
        }

        test("each step of taking over a program has a request of its own") {
            val requests = mutableListOf<String>()
            val (core, engine) = fakeCore { request ->
                requests += "${request.method.value} ${request.url.encodedPath}?${request.url.encodedQuery}"
                respondJson("""{"connectionId":"1","program":"RADARR","name":"Radarr","id":"1"}""")
            }
            val client = ProgramImportsApiClient(core)
            client.getSources().sources.shouldBeEmpty()
            client.connect(ConnectProgramBody(ImportProgram.RADARR, "http://radarr.test", "key")).program shouldBe ImportProgram.RADARR
            client.disconnect("1")
            client.startPreview(PreviewProgramBody("1")) shouldBe true
            client.getPreview()?.id shouldBe "1"
            client.getPreviewTitles(ProgramPreviewGroup.NEW, query = "alien", cursor = "100").items.shouldBeEmpty()
            client.startImport(ImportProgramBody("1")) shouldBe true
            client.cancel()
            client.getProblems(source).shouldBeEmpty()
            client.getHandover(source).managedCount shouldBe 0
            client.handOver(source, HandOverBody())
            client.handBack(source)
            client.forget(source)
            requests shouldBe listOf(
                "GET /api/admin/program-imports?",
                "POST /api/admin/program-imports/connect?",
                "DELETE /api/admin/program-imports/connections/1?",
                "POST /api/admin/program-imports/preview?",
                "GET /api/admin/program-imports/preview?",
                "GET /api/admin/program-imports/preview/titles?group=NEW&query=alien&cursor=100",
                "POST /api/admin/program-imports/preview/import?",
                "DELETE /api/admin/program-imports/run?",
                "GET /api/admin/program-imports/abc/problems?",
                "GET /api/admin/program-imports/abc/handover?",
                "POST /api/admin/program-imports/abc/handover?",
                "DELETE /api/admin/program-imports/abc/handover?",
                "DELETE /api/admin/program-imports/abc?",
            )
            engine.close()
        }

        test("something else can be running, and there can be no preview") {
            var status = HttpStatusCode.Conflict
            val (core, engine) = fakeCore { respond("Couldn't connect to Radarr.", status) }
            val client = ProgramImportsApiClient(core)
            client.startPreview(PreviewProgramBody("1")) shouldBe false
            client.startImport(ImportProgramBody("1")) shouldBe false
            status = HttpStatusCode.UnprocessableEntity
            val body = ConnectProgramBody(ImportProgram.RADARR, "http://radarr.test", "secret-key")
            shouldThrow<AnyStreamClientException> { client.connect(body) }.message shouldBe "Couldn't connect to Radarr."
            "$body" shouldNotContain "secret-key"
            status = HttpStatusCode.NoContent
            client.getPreview().shouldBeNull()
            engine.close()
        }
    })
