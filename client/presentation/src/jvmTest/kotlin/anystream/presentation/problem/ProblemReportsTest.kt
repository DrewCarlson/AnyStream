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
package anystream.presentation.problem

import anystream.client.json
import anystream.models.MediaLinkId
import anystream.models.ProblemType
import anystream.models.api.MAX_PROBLEM_TEXT_LENGTH
import anystream.models.api.ProblemReport
import anystream.models.api.ProblemReportBody
import anystream.models.api.ProblemReportsResponse
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.present
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpStatusCode
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private const val PROBLEMS = "/api/problems"

class ProblemReportsTest :
    FunSpec({
        val target = ProblemTarget(mediaLinkId = MediaLinkId("file"), position = 5.minutes)

        fun page(
            vararg ids: Int,
            next: String? = null,
        ) = json.encodeToString(
            ProblemReportsResponse(
                reports = ids.map { ProblemReport(it, ProblemType.SOUND, title = "Movie $it", createdAt = Instant.fromEpochSeconds(0)) },
                nextCursor = next,
            ),
        )

        test("a report is sent once and keeps what was written when that fails") {
            val server = FakeServer()
            val client = server.client()
            var isDismissed = false
            present({ produceProblemForm(client, target, onDismiss = { isDismissed = true }) ?: Unit }) { models ->
                val empty = models.awaitModel<ProblemFormModel>()
                empty.canSend shouldBe false
                empty.onSend()
                server.requests.none { it.url.encodedPath == PROBLEMS } shouldBe true
                empty.onTypeChanged(ProblemType.SOUND)
                empty.onTextChanged(" No voices ")
                val written = models.awaitModel<ProblemFormModel> { it.canSend && it.text.isNotEmpty() }
                written.onSend()
                val failed = models.awaitModel<ProblemFormModel> { it.error != null }
                failed.error shouldContain "Check your connection"
                failed.text shouldBe " No voices "

                server.bodies[PROBLEMS] = { "" }
                server.statuses[PROBLEMS] = HttpStatusCode.TooManyRequests
                failed.onSend()
                val refused = models.awaitModel<ProblemFormModel> { "tomorrow" in it.error.orEmpty() }

                server.statuses[PROBLEMS] = HttpStatusCode.Created
                refused.onSend()
                val sent = models.awaitModel<ProblemFormModel> { it.isSent }
                sent.canSend shouldBe false
                sent.onSend()
                sent.onDismiss()
            }
            isDismissed shouldBe true
            val reports = server.requests.filter { it.url.encodedPath == PROBLEMS }
            reports.size shouldBe 3
            val body = reports
                .last()
                .body
                .toByteArray()
                .decodeToString()
            json.decodeFromString<ProblemReportBody>(body) shouldBe
                ProblemReportBody(ProblemType.SOUND, "No voices", mediaLinkId = MediaLinkId("file"), position = 5.minutes)
        }

        test("something else needs a description, which has a limit") {
            val client = FakeServer().client()
            present({ produceProblemForm(client, target, onDismiss = {}) ?: Unit }) { models ->
                models.awaitModel<ProblemFormModel>().onTypeChanged(ProblemType.OTHER)
                val chosen = models.awaitModel<ProblemFormModel> { it.type == ProblemType.OTHER }
                chosen.canSend shouldBe false
                chosen.onTextChanged("a".repeat(MAX_PROBLEM_TEXT_LENGTH + 1))
                val written = models.awaitModel<ProblemFormModel> { it.canSend }
                written.text.length shouldBe MAX_PROBLEM_TEXT_LENGTH
            }
        }

        test("own reports are loaded in pages, also after a failure") {
            val server = FakeServer()
            val presenter = ProblemReportsScreenPresenter(server.client())
            present({ presenter.model(ProblemReportsScreenProps()) }) { models ->
                val failed = models.awaitModel<ProblemReportsScreenModel> { it.failure != null && !it.isLoading }
                failed.reports shouldBe null
                server.bodies[PROBLEMS] = { page(3, 2, next = "2") }
                failed.onRetry()
                val first = models.awaitModel<ProblemReportsScreenModel> { it.reports?.size == 2 && !it.isLoading }
                first.hasMore shouldBe true
                server.bodies[PROBLEMS] = { page(1) }
                first.onLoadMore()
                models.awaitModel<ProblemReportsScreenModel> { it.reports?.size == 3 && !it.isLoading }.hasMore shouldBe false
            }
            server.requests
                .last()
                .url.parameters["cursor"] shouldBe "2"
        }

        test("an older server is recognized") {
            val server = FakeServer()
            server.bodies[PROBLEMS] = { "<html></html>" }
            server.contentTypes[PROBLEMS] = "text/html"
            val presenter = ProblemReportsScreenPresenter(server.client())
            present({ presenter.model(ProblemReportsScreenProps()) }) { models ->
                models
                    .awaitModel<ProblemReportsScreenModel> { it.failure != null && !it.isLoading }
                    .failure
                    .shouldNotBeNull() shouldContain "Update your server"
            }
        }

        test("a report names the title and the episode") {
            val report = ProblemReport(1, ProblemType.WRONG_TITLE, title = "Pilot", createdAt = Instant.fromEpochSeconds(0))
            report.run { heading to summary } shouldBe ("Pilot" to "Wrong title")
            report.copy(type = null, showTitle = "Show", season = 1, episode = 2).run { heading to summary } shouldBe
                ("Show" to "Problem · S1 · E2 · Pilot")
        }
    })
