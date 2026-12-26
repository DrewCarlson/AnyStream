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

import anystream.models.DirectoryId
import anystream.models.MediaLinkId
import anystream.models.ProblemCode
import anystream.models.api.ItemVerbState
import anystream.models.api.ProblemGroupMatchBody
import anystream.models.api.ProblemGroupResult
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import kotlinx.coroutines.cancel

class ActivityApiClientTest :
    FunSpec({
        test("active activity includes previews without paging through history") {
            val (core, _) = fakeCore { request ->
                request.url.encodedPath shouldBe "/api/activity/active"
                respondJson(
                    """{"operations":[],"previews":[{"mediaLinkId":"video","libraryId":"library",
"libraryName":"Movies","fileName":"Movie.mp4","startedAt":1}]}""",
                )
            }
            try {
                val activity = ActivityApiClient(core).active()
                activity.operations shouldBe emptyList()
                activity.previews.single().fileName shouldBe "Movie.mp4"
            } finally {
                core.http.close()
                core.scope.cancel()
            }
        }

        test("item pages send category, folder, and both cursor fields") {
            val (core, _) = fakeCore { request ->
                request.url.encodedPath shouldBe "/api/activity/items"
                request.url.parameters["verbState"] shouldBe "BROKEN"
                request.url.parameters["directoryId"] shouldBe "folder"
                request.url.parameters["before"] shouldBe "100"
                request.url.parameters["beforeId"] shouldBe "item"
                respondJson("""{"items":[],"nextBefore":90,"nextBeforeId":"next"}""")
            }
            try {
                val page = ActivityApiClient(core).listItems(
                    verbState = ItemVerbState.BROKEN,
                    directoryId = DirectoryId("folder"),
                    beforeUpdatedAt = 100,
                    beforeMediaLinkId = MediaLinkId("item"),
                )
                page.nextBefore shouldBe 90
                page.nextBeforeId shouldBe MediaLinkId("next")
            } finally {
                core.http.close()
                core.scope.cancel()
            }
        }
        test("files with a problem are listed by folder and changed with one request") {
            val (core, _) = fakeCore { request ->
                when (request.url.encodedPath) {
                    "/api/activity/problems/groups" -> {
                        request.url.parameters["directoryId"] shouldBe "root"
                        request.url.parameters["problem"] shouldBe "NO_MATCH"
                        request.url.parameters["offset"] shouldBe "25"
                        respondJson(
                            """{"groups":[{"name":"Dark","libraryId":"tv","libraryName":"TV","mediaKind":"TV","files":2,
"problems":{"NO_MATCH":2},"directoryId":"dark"}],"total":26,"files":300}""",
                        )
                    }

                    "/api/activity/problems/groups/dark/files" -> {
                        request.url.parameters["section"] shouldBe "Season 1/"
                        respondJson("[]")
                    }

                    "/api/activity/problems/retry" -> {
                        request.method shouldBe HttpMethod.Post
                        respondJson("""{"files":300}""")
                    }

                    else -> {
                        request.url.encodedPath shouldBe "/api/activity/problems/groups/dark/match"
                        request.method shouldBe HttpMethod.Post
                        respondJson("""{"files":2,"skipped":1}""")
                    }
                }
            }
            try {
                val activity = ActivityApiClient(core)
                val page = activity.problemGroups(directoryId = DirectoryId("root"), problem = ProblemCode.NO_MATCH, offset = 25)
                page.nextOffset shouldBe null
                val group = page.groups.single()
                group.problems shouldBe mapOf(ProblemCode.NO_MATCH to 2)
                activity.problemGroupFiles(group.directoryId!!, "Season 1/") shouldBe emptyList()
                activity.matchProblemGroup(group.directoryId!!, ProblemGroupMatchBody("wire:tv:1")) shouldBe ProblemGroupResult(2, 1)
                activity.retryProblems(ProblemCode.PROBE_FAILED).files shouldBe 300
            } finally {
                core.http.close()
                core.scope.cancel()
            }
        }
        test("history pages preserve filters and decode the next cursor") {
            val (core, _) = fakeCore { request ->
                request.url.parameters["state"] shouldBe "Running"
                request.url.parameters["kind"] shouldBe "REFRESH_METADATA"
                request.url.parameters["before"] shouldBe "42"
                request.url.parameters["limit"] shouldBe "25"
                respondJson("""{"operations":[],"nextBefore":12}""")
            }
            try {
                ActivityApiClient(
                    core,
                ).listOperations(state = "Running", kind = "REFRESH_METADATA", before = 42, limit = 25).nextBefore shouldBe
                    12
            } finally {
                core.http.close()
                core.scope.cancel()
            }
        }
        test("tasks use the cursor and cancellation uses the operation endpoint") {
            val (core, _) = fakeCore { request ->
                if (request.method == HttpMethod.Post) {
                    request.url.encodedPath shouldBe "/api/activity/operations/9/cancel"
                    respondJson("{}")
                } else {
                    request.url.encodedPath shouldBe "/api/activity/operations/9/tasks"
                    request.url.parameters["before"] shouldBe "8"
                    respondJson("""{"tasks":[],"nextBefore":null}""")
                }
            }
            try {
                val api = ActivityApiClient(core)
                api.operationTasks(9, before = 8).nextBefore shouldBe null
                api.cancelOperation(9)
            } finally {
                core.http.close()
                core.scope.cancel()
            }
        }
    })
