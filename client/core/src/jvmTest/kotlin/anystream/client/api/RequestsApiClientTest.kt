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
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.QualityProfileId
import anystream.models.ReleaseSearchId
import anystream.models.RequestFilter
import anystream.models.RequestIssue
import anystream.models.RequestNews
import anystream.models.RequestProblem
import anystream.models.RequestProgress
import anystream.models.RequestScope
import anystream.models.RequestState
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.AcquisitionProblem
import anystream.models.api.ApproveRequestsBody
import anystream.models.api.CreateRequestBody
import anystream.models.api.DenyRequestsBody
import anystream.models.api.DownloadReleaseBody
import anystream.models.api.MediaRequest
import anystream.models.api.Notification
import anystream.models.api.NotificationBatch
import anystream.models.api.RequestOptions
import anystream.models.api.RequestReview
import anystream.models.api.RequestTargetBody
import anystream.models.api.RequestToReview
import anystream.models.api.RequestsResponse
import anystream.models.api.RequestsResult
import anystream.models.api.RequestsToReviewResponse
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.count
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class RequestsApiClientTest :
    FunSpec({
        val time = Instant.parse("2026-12-28T10:00:00Z")
        val request = MediaRequest(
            id = 7,
            remoteId = "tmdb:movie:1",
            mediaKind = MediaKind.MOVIE,
            title = "Movie",
            progress = RequestProgress.READY,
            createdAt = time,
            news = RequestNews.READY,
            newsAt = time,
            isUnseen = true,
        )
        val row = RequestToReview(setOf(7), request, RequestState.OPEN)

        test("each action has a request of its own") {
            val sent = mutableListOf<String>()
            val (core, engine) = fakeCore { call ->
                val path = call.url.encodedPath
                val body = (call.body as? TextContent)?.text?.let { " $it" }.orEmpty()
                sent += "${call.method.value} $path?${call.url.encodedQuery}$body"
                when {
                    path.endsWith("/search") -> {
                        respondJson("[]")
                    }

                    path.endsWith("/count") -> {
                        respondJson("""{"waiting":3}""")
                    }

                    path.endsWith("/review") -> {
                        respondJson(json.encodeToString(RequestReview(row)))
                    }

                    path.endsWith("/target") -> {
                        respondJson("""{"target":{"metadataId":"movie"}}""")
                    }

                    path.endsWith("/options") -> {
                        respondJson("{}")
                    }

                    path.endsWith("/7") || (path.endsWith("/requests") && call.method == HttpMethod.Post) -> {
                        respondJson(json.encodeToString(request))
                    }

                    else -> {
                        respondJson("{}")
                    }
                }
            }
            val client = RequestsApiClient(core, emptyFlow())
            client.search("a b").shouldBeEmpty()
            client.getOptions("tmdb:tv:1").canRequest shouldBe false
            client.create(CreateRequestBody("tmdb:tv:1", RequestScope.ALL_EPISODES)) shouldBe request
            client.getOwn(cursor = "9").requests.shouldBeEmpty()
            client.get(7) shouldBe request
            client.getAll(RequestFilter.ACTIVE).requests.shouldBeEmpty()
            client.getAll(RequestFilter.DONE, cursor = "20")
            client.getCount() shouldBe 3
            client.getReview(7, LibraryId("movies"), QualityProfileId("hd")).request shouldBe row
            client.approve(ApproveRequestsBody(setOf(7), LibraryId("movies"))).failures shouldBe emptyMap()
            client.getTarget(RequestTargetBody(setOf(7), season = 2)).target.metadataId shouldBe MetadataId("movie")
            client.deny(DenyRequestsBody(setOf(7), "No room"))
            client.stop(setOf(7, 8))
            client.markSeen(emptySet(), time)
            client.markSeen(setOf(7), time)
            client.withdraw(7)
            sent shouldBe listOf(
                "GET /api/requests/search?query=a+b",
                "GET /api/requests/titles/tmdb:tv:1/options?",
                """POST /api/requests? {"remoteId":"tmdb:tv:1","scope":"ALL_EPISODES"}""",
                "GET /api/requests?cursor=9",
                "GET /api/requests/7?",
                "GET /api/requests/all?state=ACTIVE",
                "GET /api/requests/all?state=DONE&cursor=20",
                "GET /api/requests/count?",
                "GET /api/requests/7/review?libraryId=movies&qualityProfileId=hd",
                """POST /api/requests/approve? {"ids":[7],"libraryId":"movies","qualityProfileId":null}""",
                """POST /api/requests/target? {"ids":[7],"season":2,"libraryId":null,"qualityProfileId":null}""",
                """POST /api/requests/deny? {"ids":[7],"reason":"No room"}""",
                """POST /api/requests/stop? {"ids":[7,8]}""",
                """PUT /api/requests/seen? {"ids":[7],"until":"2026-12-28T10:00:00Z"}""",
                "GET /api/requests?",
                "DELETE /api/requests/7?",
                "GET /api/requests?",
            )
            engine.close()
        }

        test("the server says why something isn't possible, and newer servers can know more") {
            var answer = """{"problem":"DOWNLOAD_STARTED"}"""
            val (core, engine) = fakeCore { respondJson(answer, HttpStatusCode.Conflict) }
            val client = RequestsApiClient(core, emptyFlow())
            shouldThrow<RequestsException> { client.withdraw(7) }.problem shouldBe RequestProblem.DOWNLOAD_STARTED
            answer = """{"problem":"NOT_REQUESTABLE","serverIssue":"LIBRARY_NOT_SET_UP"}"""
            shouldThrow<RequestsException> { client.get(7) }.serverIssue shouldBe RequestIssue.LIBRARY_NOT_SET_UP
            answer = """{"problem":"FROM_A_NEWER_SERVER"}"""
            shouldThrow<RequestsException> { client.get(7) }.problem.shouldBeNull()
            answer = "<html>"
            shouldThrow<AnyStreamClientException> { client.get(7) }
            engine.close()
        }

        test("a release that is chosen for requests can come too late, and other failures are those of the download") {
            var answer = """{"problem":"ALREADY_DECIDED"}"""
            val (core, engine) = fakeCore { respondJson(answer, HttpStatusCode.Conflict) }
            val client = AcquisitionsApiClient(core)
            val search = ReleaseSearchId("search")
            val chosen = DownloadReleaseBody("release", requestIds = setOf(7))
            shouldThrow<RequestsException> { client.downloadRelease(search, chosen) }.problem shouldBe RequestProblem.ALREADY_DECIDED
            // Both know that name.
            answer = """{"problem":"TITLE_NOT_FOUND"}"""
            shouldThrow<AcquisitionsException> { client.downloadRelease(search, chosen) }.problem shouldBe
                AcquisitionProblem.TITLE_NOT_FOUND
            answer = """{"problem":"ALREADY_DECIDED"}"""
            shouldThrow<AcquisitionsException> { client.downloadRelease(search, DownloadReleaseBody("release")) }.problem.shouldBeNull()
            engine.close()
        }

        test("only the own changes and lost ones load the own requests again") {
            val (core, engine) = fakeCore { respondJson("{}") }
            val events = flowOf(
                Notification.RequestsChanged(UserId("lea")),
                Notification.RequestsToReviewChanged,
                Notification.AcquisitionsChanged,
                Notification.ResyncRequired,
            )
            val client = RequestsApiClient(core, events)
            // With the one at the start.
            client.changes.count() shouldBe 3
            client.reviewChanges.count() shouldBe 3
            engine.close()
        }

        test("news follow the events, and belong to the user who is signed in") {
            val events = MutableSharedFlow<Notification>(extraBufferCapacity = 8)
            var own: List<MediaRequest>? =
                listOf(request, MediaRequest(8, "2", mediaKind = MediaKind.MOVIE, title = "Seen", createdAt = time))
            val (core, engine) = fakeCore {
                own?.let { respondJson(json.encodeToString(RequestsResponse(it))) } ?: respondJson("", HttpStatusCode.NotFound)
            }
            core.sessionManager.writeUser(UserPublic(UserId("lea"), "lea", "Lea"))
            val client = RequestsApiClient(core, events)
            withTimeout(10.seconds) {
                coroutineScope {
                    val job = launch(start = CoroutineStart.UNDISPATCHED) { client.keepNews() }
                    client.news.first { it.isNotEmpty() } shouldBe listOf(request)
                    val newer =
                        MediaRequest(
                            9,
                            "3",
                            mediaKind = MediaKind.TV,
                            title = "New",
                            createdAt = time,
                            newsAt = time + 1.seconds,
                            isUnseen = true,
                        )
                    own = listOf(request, newer)
                    events.emit(Notification.RequestsChanged(UserId("lea")))
                    client.news.first { it.size == 2 } shouldBe listOf(newer, request)
                    // An older server, or none at all.
                    own = null
                    core.sessionManager.writeUser(UserPublic(UserId("tom"), "tom", "Tom"))
                    client.news.first { it.isEmpty() }
                    job.cancel()
                }
            }
            engine.close()
        }

        test("answers of other versions can be read") {
            json
                .decodeFromString<MediaRequest>(
                    """{"id":1,"remoteId":"1","mediaKind":"MOVIE","title":"Movie","createdAt":"$time","progress":"TELEPORTING","news":"BIRTHDAY","more":1}""",
                ).run {
                    progress.shouldBeNull()
                    news.shouldBeNull()
                    isActive shouldBe false
                }
            json.decodeFromString<RequestOptions>("""{"latestSeason":{"number":2}}""").run {
                canRequest shouldBe false
                needsApproval shouldBe true
                latestSeason?.episodeCount shouldBe 0
            }
            json
                .decodeFromString<RequestsToReviewResponse>(
                    """{"requests":[{"ids":[1],"request":${json.encodeToString(request)},"state":"DREAMING","issue":"BOREDOM"}]}""",
                ).requests
                .single()
                .run {
                    state.shouldBeNull()
                    issue.shouldBeNull()
                    needsApproval shouldBe false
                }
            json.decodeFromString<RequestsResult>("""{"failures":{"7":"ALREADY_DECIDED","8":"OTHER"}}""").failures shouldBe
                mapOf(7 to RequestProblem.ALREADY_DECIDED, 8 to null)
            // Without the ids, as servers read them that don't know requests.
            json.decodeFromString<DownloadReleaseBody>("""{"releaseId":"release"}""").requestIds.shouldBeEmpty()
            json.encodeToString(DownloadReleaseBody("release")) shouldContain "requestIds"
            RequestIssue.WAS_DELETED.needsPerson shouldBe true
        }

        test("events are read as they're sent") {
            val batch = NotificationBatch(listOf(Notification.RequestsChanged(UserId("lea")), Notification.RequestsToReviewChanged))
            val text = json.encodeToString(NotificationBatch.serializer(), batch)
            text shouldContain "requests.changed"
            text shouldContain "requests.to_review_changed"
            json.decodeFromString(NotificationBatch.serializer(), text) shouldBe batch
        }

        test("what was known stays while the server doesn't answer, and it's asked again") {
            val events = MutableSharedFlow<Notification>(extraBufferCapacity = 8)
            var isAway = false
            var asked = 0
            val answer = RequestsResponse(listOf(request), canRequest = true)
            val (core, engine) = fakeCore {
                asked++
                if (isAway) respondJson("", HttpStatusCode.BadGateway) else respondJson(json.encodeToString(answer))
            }
            core.sessionManager.writeUser(UserPublic(UserId("lea"), "lea", "Lea"))
            val client = RequestsApiClient(core, events)
            withTimeout(20.seconds) {
                coroutineScope {
                    isAway = true
                    val first = launch { client.keepNews() }
                    // Without another event.
                    delay(1.seconds)
                    isAway = false
                    client.own.first { it != null }?.canRequest shouldBe true
                    isAway = true
                    val before = asked
                    events.emit(Notification.ResyncRequired)
                    while (asked == before) delay(10)
                    first.cancelAndJoin()
                    val second = launch { client.keepNews() }
                    delay(1.seconds)
                    client.own.value?.latest shouldBe listOf(request)
                    second.cancel()
                }
            }
            engine.close()
        }

        test("news of requests that are older than the latest ones aren't missed") {
            val old = MediaRequest(
                2,
                "2",
                mediaKind = MediaKind.MOVIE,
                title = "Old",
                createdAt = time,
                news = RequestNews.READY,
                newsAt = time + 5.seconds,
                isUnseen = true,
            )
            val (core, engine) = fakeCore { asked ->
                val isUnseen = asked.url.parameters["unseen"] == "true"
                val answer = if (isUnseen) RequestsResponse(listOf(request, old)) else RequestsResponse(listOf(request), nextCursor = "7")
                respondJson(json.encodeToString(answer))
            }
            core.sessionManager.writeUser(UserPublic(UserId("lea"), "lea", "Lea"))
            val client = RequestsApiClient(core, emptyFlow())
            withTimeout(10.seconds) {
                coroutineScope {
                    val job = launch { client.keepNews() }
                    client.news.first { it.isNotEmpty() } shouldBe listOf(old, request)
                    job.cancel()
                }
            }
            client.own.value?.latest shouldBe listOf(request)
            client.own.value?.isComplete shouldBe false
            engine.close()
        }
    })
