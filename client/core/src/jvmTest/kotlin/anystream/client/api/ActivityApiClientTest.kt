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
import anystream.models.api.ItemVerbState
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
