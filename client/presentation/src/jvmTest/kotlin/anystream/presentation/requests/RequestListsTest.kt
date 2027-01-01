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
package anystream.presentation.requests

import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.Permission
import anystream.models.QualityProfileId
import anystream.models.RequestFilter
import anystream.models.RequestIssue
import anystream.models.RequestNews
import anystream.models.RequestProblem
import anystream.models.RequestProgress
import anystream.models.RequestScope
import anystream.models.RequestState
import anystream.models.api.AcquisitionTarget
import anystream.models.api.ApproveRequestsBody
import anystream.models.api.CreateRequestBody
import anystream.models.api.DenyRequestsBody
import anystream.models.api.DownloadLibrary
import anystream.models.api.DownloadReleaseBody
import anystream.models.api.QualityProfileInfo
import anystream.models.api.QualityProfilesResponse
import anystream.models.api.RequestError
import anystream.models.api.RequestLibrary
import anystream.models.api.RequestOptions
import anystream.models.api.RequestReview
import anystream.models.api.RequestTarget
import anystream.models.api.RequestTargetBody
import anystream.models.api.RequestToReview
import anystream.models.api.RequestedSeason
import anystream.models.api.RequestsResult
import anystream.models.api.SeasonOffer
import anystream.models.api.SeenRequestsBody
import anystream.presentation.awaitModel
import anystream.presentation.present
import anystream.presentation.releases.ReleaseListPresenter
import anystream.presentation.releases.SEARCHES
import anystream.presentation.releases.release
import anystream.presentation.releases.search
import anystream.presentation.releases.startedDownload
import anystream.presentation.settings.things.answer
import anystream.presentation.settings.things.count
import anystream.presentation.settings.things.sent
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Duration.Companion.seconds

class RequestListsTest :
    FunSpec({
        test("opening the own requests marks their news as seen, and they stay marked in the list") {
            val requests = FakeRequests()
            requests.own = listOf(
                request(2, progress = RequestProgress.DENIED, answer = "Too long", news = RequestNews.DENIED, newsAt = start),
                request(1, canWithdraw = true),
            )
            val presenter = RequestsScreenPresenter(requests.client())
            present({ presenter.model(RequestsScreenProps()) }) { models ->
                val list = models
                    .awaitModel<RequestsScreenModel> { model ->
                        model.requests?.any { it.isNew } == true
                    }.requests
                    .shouldNotBeNull()
                list.map { it.status?.text } shouldBe listOf("Denied", "Waiting for approval")
                list.map { it.isNew } shouldBe listOf(true, false)
                list.map { it.onWithdraw != null } shouldBe listOf(false, true)
                list.map { it.onRequestAgain != null } shouldBe listOf(true, false)
                list.first().onRequestAgain?.invoke()
                models.awaitModel<RequestsScreenModel> { it.feedback.message == "Requested" }
            }
            requests.server.sent<SeenRequestsBody>(HttpMethod.Put, "$REQUESTS/seen").first() shouldBe SeenRequestsBody(setOf(2), start)
            requests.server.sent<CreateRequestBody>(HttpMethod.Post, REQUESTS) shouldBe listOf(CreateRequestBody("wire:movie:2"))
        }

        test("a season that isn't the latest one anymore isn't requested again") {
            val requests = FakeRequests()
            requests.own = listOf(request(kind = MediaKind.TV, season = 5, progress = RequestProgress.DENIED))
            requests.server.answer("$REQUESTS/titles/wire:movie:1/options", RequestOptions(true, latestSeason = SeasonOffer(6, 8)))
            val presenter = RequestsScreenPresenter(requests.client())
            present({ presenter.model(RequestsScreenProps()) }) { models ->
                fun again() = (models.value as RequestsScreenModel).requests?.single()?.onRequestAgain
                models.awaitModel<RequestsScreenModel> { again() != null }
                again()?.invoke()
                models.awaitModel<RequestsScreenModel> { it.feedback.message != null }.feedback.message shouldBe
                    "There's a newer season by now. Open the show to request it."
                requests.server.count(HttpMethod.Post, REQUESTS) shouldBe 0
                requests.server.answer("$REQUESTS/titles/wire:movie:1/options", RequestOptions(true, latestSeason = SeasonOffer(5, 8)))
                again()?.invoke()
                models.awaitModel<RequestsScreenModel> { it.feedback.message == "Requested" }
            }
            requests.server
                .sent<CreateRequestBody>(HttpMethod.Post, REQUESTS)
                .single()
                .scope shouldBe RequestScope.LATEST_SEASON
        }

        test("own requests that couldn't be loaded can be loaded again") {
            val requests = FakeRequests()
            requests.server.statuses[REQUESTS] = HttpStatusCode.InternalServerError
            val presenter = RequestsScreenPresenter(requests.client())
            present({ presenter.model(RequestsScreenProps()) }) { models ->
                val failed = models.awaitModel<RequestsScreenModel> { it.failure != null }
                failed.failure shouldBe "Couldn't load your requests"
                failed.requests.shouldBeNull()
                requests.server.statuses -= REQUESTS
                failed.onRetry()
                models.awaitModel<RequestsScreenModel> { it.requests != null }.requests?.shouldBeEmpty()
            }
        }

        fun FakeRequests.review(
            vararg permissions: Permission = arrayOf(Permission.ManageTorrents),
            block: suspend (StateFlow<Any>) -> Unit,
        ) {
            val client = client(*permissions)
            val releases = RequestReleasesPresenter(client, ReleaseListPresenter(client))
            val presenter = RequestsToReviewPresenter(client, RequestReviewPresenter(client), releases)
            present({ presenter.model(RequestsToReviewProps()) }, block)
        }

        suspend fun StateFlow<Any>.row(isExpected: (RequestRow) -> Boolean = { true }): RequestRow =
            awaitModel<RequestsToReviewModel> { model -> model.requests?.singleOrNull()?.let(isExpected) == true }.requests!!.single()

        fun FakeRequests.open(vararg items: RequestToReview) {
            rows = mapOf("OPEN" to items.toList())
        }

        fun FakeRequests.active(vararg items: RequestToReview) {
            rows = mapOf("ACTIVE" to items.toList())
        }

        test("only those who manage downloads see the requests of others") {
            val requests = FakeRequests()
            requests.review(Permission.ManageCollection) { models ->
                models.awaitModel<RequestsToReviewModel>().isForbidden shouldBe true
                delay(1.seconds)
            }
            requests.server.count(HttpMethod.Get, "$REQUESTS/all") shouldBe 0
        }

        test("an approved request stays in the list until its download starts") {
            val requests = FakeRequests()
            requests.server.answer("$REQUESTS/approve", RequestsResult())
            requests.open(toReview(request()))
            requests.review { models ->
                val open = models.row()
                open.buttons shouldBe listOf(RequestAction.APPROVE, RequestAction.CHOOSE_RELEASE, RequestAction.DENY)
                open.status.shouldBeNull()
                val searching = request(progress = RequestProgress.SEARCHING)
                requests.active(toReview(searching, RequestState.STARTING, isGranted = true))
                open.onAction(RequestAction.APPROVE)
                val looking = models.row { it.status != null && !it.isBusy }
                looking.status?.text shouldBe "Looking for a download…"
                looking.buttons.shouldBeEmpty()

                val loading = request(progress = RequestProgress.DOWNLOADING)
                requests.active(toReview(loading, RequestState.APPROVED, isGranted = true))
                models.row { it.status?.text == "Approved" }.issue.shouldBeNull()
            }
            requests.server.sent<ApproveRequestsBody>(HttpMethod.Post, "$REQUESTS/approve") shouldBe listOf(ApproveRequestsBody(setOf(1)))
        }

        test("the row says that nothing was found, and what failed") {
            val requests = FakeRequests()
            requests.server.answer("$REQUESTS/approve", RequestsResult())
            requests.open(toReview(request()))
            requests.review { models ->
                val open = models.row()
                val searching = request(progress = RequestProgress.NOT_FOUND_YET)
                requests.active(toReview(searching, RequestState.STARTING, RequestIssue.NOTHING_FOUND, isGranted = true, canDeny = true))
                open.onAction(RequestAction.APPROVE)
                val row = models.row { it.issue != null }
                row.issue shouldBe "No releases found yet. The server keeps looking."
                row.status.shouldBeNull()
                row.buttons shouldBe listOf(RequestAction.TRY_AGAIN, RequestAction.CHOOSE_RELEASE)
                row.menu shouldBe listOf(RequestAction.OPTIONS, RequestAction.DENY)
                models.row { !it.isBusy }.onAction(RequestAction.TRY_AGAIN)
                val again = models.awaitModel<RequestsToReviewModel> { it.feedback.message != null }.feedback
                again.message shouldBe "The server tries it again."
                again.isError shouldBe false
            }
        }

        test("a request that couldn't be approved stays open and says why") {
            val requests = FakeRequests()
            requests.server.answer("$REQUESTS/approve", RequestsResult(mapOf(1 to RequestProblem.NO_LIBRARY)))
            requests.open(toReview(request()))
            requests.review { models ->
                models.row().onAction(RequestAction.APPROVE)
                val refused = models.awaitModel<RequestsToReviewModel> { it.feedback.message != null }
                refused.feedback.message shouldBe "Anna can't use this library."
                models.row { !it.isBusy }.buttons.first() shouldBe RequestAction.APPROVE
                refused.feedback.onShown()

                requests.server.answer("$REQUESTS/approve", RequestError(RequestProblem.ALREADY_DECIDED))
                requests.server.statuses["$REQUESTS/approve"] = HttpStatusCode.Conflict
                requests.open()
                models.row { !it.isBusy }.onAction(RequestAction.APPROVE)
                models.awaitModel<RequestsToReviewModel> { it.feedback.message != null && it.requests?.isEmpty() == true }.feedback.run {
                    message shouldBe "Somebody else has already decided about this request."
                    isError shouldBe true
                }
            }
        }

        test("all episodes are only approved after a look at what that means") {
            val requests = FakeRequests()
            val item = toReview(request(kind = MediaKind.TV, title = "The Bear"), requesters = listOf(anna, ben), ids = setOf(1, 2))
            requests.open(item)
            val movies = RequestLibrary(DownloadLibrary(LibraryId("a"), "Shows", MediaKind.TV, isSetUp = true))
            val others =
                RequestLibrary(DownloadLibrary(LibraryId("b"), "More shows", MediaKind.TV, isSetUp = true), withoutAccess = listOf(ben))
            requests.server.bodies["$REQUESTS/1/review"] = {
                val asked = requests.server.requests
                    .last { it.url.encodedPath == "$REQUESTS/1/review" }
                    .url.parameters
                val review = RequestReview(
                    request = item,
                    libraries = listOf(movies, others),
                    libraryId = LibraryId(asked["libraryId"] ?: "a"),
                    qualityProfileId = QualityProfileId("hd"),
                    canChooseQuality = true,
                    missingCount = 10,
                    missingBytes = 32_000_000_000,
                    goneCount = 4,
                    freeBytes = 20_000_000_000,
                )
                anystream.client.json.encodeToString(review)
            }
            val profiles = listOf(QualityProfileInfo(QualityProfileId("hd"), "1080p"), QualityProfileInfo(QualityProfileId("uhd"), "2160p"))
            requests.server.answer("/api/quality-profiles", QualityProfilesResponse(profiles))
            requests.server.answer("$REQUESTS/approve", RequestsResult(mapOf(2 to RequestProblem.NO_LIBRARY)))
            requests.review { models ->
                models.row().onAction(RequestAction.APPROVE)
                val review = models.awaitModel<RequestsToReviewModel> { it.review?.quality != null }.review.shouldNotBeNull()
                requests.server.count(HttpMethod.Post, "$REQUESTS/approve") shouldBe 0
                review.summary shouldBe "10 episodes · about 32.0 GB · 20.0 GB free"
                review.hasLittleSpace shouldBe true
                review.notes shouldBe listOf("4 deleted episodes come back")
                review.confirmLabel shouldBe "Find automatically"
                review.library?.isShown shouldBe true
                review.library?.onSelect?.invoke(LibraryId("b"))
                val other = models
                    .awaitModel<RequestsToReviewModel> { it.review?.library?.selected == LibraryId("b") && it.review.canApprove }
                    .review
                    .shouldNotBeNull()
                other.notes.last() shouldBe "Ben can't use this library. That request stays open."
                other.onApprove()
                models.awaitModel<RequestsToReviewModel> { it.review == null }
            }
            requests.server.sent<ApproveRequestsBody>(HttpMethod.Post, "$REQUESTS/approve").single() shouldBe
                ApproveRequestsBody(setOf(1, 2), LibraryId("b"))
        }

        test("denying asks for a reason that the user sees") {
            val requests = FakeRequests()
            requests.open(toReview(request()))
            requests.server.answer("$REQUESTS/deny", RequestsResult())
            requests.review { models ->
                models.row().onAction(RequestAction.DENY)
                val asked = models.awaitModel<RequestsToReviewModel> { it.denial != null }.denial.shouldNotBeNull()
                asked.question shouldBe "Deny \"Dune\"?"
                asked.note shouldBe "Anna will see it."
                asked.onReasonChanged("  Too long ")
                requests.open()
                models
                    .awaitModel<RequestsToReviewModel> { it.denial?.reason?.isNotEmpty() == true }
                    .denial
                    ?.onDeny
                    ?.invoke()
                models.awaitModel<RequestsToReviewModel> { it.denial == null && it.requests?.isEmpty() == true }
            }
            requests.server.sent<DenyRequestsBody>(HttpMethod.Post, "$REQUESTS/deny") shouldBe
                listOf(DenyRequestsBody(setOf(1), "Too long"))
        }

        test("all are approved together, and what was deleted earlier is named") {
            val requests = FakeRequests()
            requests.open(toReview(request(1)), toReview(request(2), issue = RequestIssue.WAS_DELETED), toReview(request(3)))
            requests.server.answer("$REQUESTS/approve", RequestsResult())
            requests.review { models ->
                val all = models.awaitModel<RequestsToReviewModel> { it.approveAll != null }
                all.waiting.shouldBeNull()
                all.approveAll.shouldNotBeNull().run {
                    question shouldBe "Approve 3 requests?"
                    note shouldBe "1 of them was deleted earlier."
                    onApprove()
                }
                delay(1.seconds)
                models.awaitModel<RequestsToReviewModel>().run {
                    this.requests?.any { it.isBusy } shouldBe false
                    approveAll?.count shouldBe 3
                }
            }
            requests.server
                .sent<ApproveRequestsBody>(HttpMethod.Post, "$REQUESTS/approve")
                .single()
                .ids shouldBe setOf(1, 2, 3)
        }

        test("those that need a person come first") {
            val requests = FakeRequests()
            val loading = request(1, progress = RequestProgress.DOWNLOADING, fraction = 0.5f)
            requests.active(
                toReview(loading, RequestState.APPROVED, isGranted = true),
                toReview(
                    request(2, progress = RequestProgress.PROBLEM),
                    RequestState.APPROVED,
                    RequestIssue.DOWNLOAD_FAILED,
                    canDeny = true,
                ),
            )
            requests.review { models ->
                models.awaitModel<RequestsToReviewModel>().onFilter(RequestFilter.ACTIVE)
                val rows = models.awaitModel<RequestsToReviewModel> { it.requests?.size == 2 }.requests.shouldNotBeNull()
                rows.map { it.key } shouldBe listOf(2, 1)
                rows.first().run {
                    issue shouldBe "The download failed."
                    status.shouldBeNull()
                    buttons.first() shouldBe RequestAction.TRY_AGAIN
                    menu shouldBe listOf(RequestAction.DENY)
                }
                rows.last().run {
                    status?.text shouldBe "Downloading · 50%"
                    // There is nothing to stop yet, only the download itself can be removed.
                    menu.shouldBeEmpty()
                }
            }
        }

        test("nothing is offered that is refused while the user can't watch it") {
            for (issue in listOf(RequestIssue.NOT_ALLOWED, RequestIssue.NO_ACCESS)) {
                val row = toReview(
                    request(progress = RequestProgress.PROBLEM),
                    RequestState.STARTING,
                    issue,
                    isGranted = true,
                    canDeny = true,
                ).toRow(RequestFilter.ACTIVE)
                row.buttons.shouldBeEmpty()
                row.menu shouldBe listOf(RequestAction.DENY)
            }
        }

        test("trying again without a connection doesn't speak of an approval") {
            val requests = FakeRequests()
            requests.active(
                toReview(request(progress = RequestProgress.PROBLEM), RequestState.STARTING, RequestIssue.NO_SPACE, isGranted = true),
            )
            requests.server.statuses["$REQUESTS/approve"] = HttpStatusCode.BadGateway
            requests.review { models ->
                models.awaitModel<RequestsToReviewModel>().onFilter(RequestFilter.ACTIVE)
                models.row { it.issue != null }.onAction(RequestAction.TRY_AGAIN)
                models.awaitModel<RequestsToReviewModel> { it.feedback.message != null }.feedback.run {
                    message shouldBe "That didn't work. Try again."
                    isError shouldBe true
                }
            }
        }

        fun FakeRequests.chooseRelease(
            onFinished: (String?) -> Unit,
            block: suspend (StateFlow<Any>) -> Unit,
        ) {
            val client = client(Permission.ManageTorrents)
            val presenter = RequestReleasesPresenter(client, ReleaseListPresenter(client))
            present(
                { presenter.model(RequestReleasesProps(setOf(1), "The Bear", onClose = {}, onFinished = onFinished)) },
                block,
            )
        }

        fun FakeRequests.targets(vararg seasons: RequestedSeason) =
            server.answer("$REQUESTS/target", RequestTarget(AcquisitionTarget(anystream.models.MetadataId("s1")), seasons.toList()))

        test("the releases of a show stay open until nothing is missing") {
            val requests = FakeRequests()
            requests.targets(RequestedSeason(1, missingCount = 8), RequestedSeason(2, missingCount = 10))
            requests.server.answer(SEARCHES, search(release("best")))
            requests.server.answer("$SEARCHES/s/download", startedDownload)
            requests.server.answer("$REQUESTS/approve", RequestsResult())
            val finished = mutableListOf<String?>()
            requests.chooseRelease({ finished += it }) { models ->
                val first = models.awaitModel<RequestReleasesModel> { it.releases?.best != null }
                first.heading shouldBe "Releases for The Bear"
                first.seasons.map { Triple(it.label, it.text, it.isSelected) } shouldBe
                    listOf(Triple("Season 1", "8 missing", true), Triple("Season 2", "10 missing", false))
                first.onFindRest.shouldBeNull()
                first.hasAdded shouldBe false
                requests.targets(RequestedSeason(1, loadingCount = 8), RequestedSeason(2, missingCount = 10))
                first.releases?.run { onDownload(best.shouldNotBeNull(), null, false) }
                val next = models.awaitModel<RequestReleasesModel> { model -> model.hasAdded && model.seasons.first().text == "added" }
                next.seasons.first().isSelected shouldBe true
                finished.shouldBeEmpty()
                next.onFindRest.shouldNotBeNull().invoke()
                models.awaitModel<RequestReleasesModel> { finished.isNotEmpty() && !it.isBusy }
            }
            requests.server
                .sent<DownloadReleaseBody>(HttpMethod.Post, "$SEARCHES/s/download")
                .single()
                .requestIds shouldBe setOf(1)
            requests.server.sent<RequestTargetBody>(HttpMethod.Post, "$REQUESTS/target").map { it.season } shouldBe listOf(null, 1)
            requests.server.count(HttpMethod.Post, "$REQUESTS/approve") shouldBe 1
        }

        test("the releases of a movie close after a choice, but not when somebody was faster") {
            val requests = FakeRequests()
            requests.targets()
            requests.server.answer(SEARCHES, search(release("best")))
            requests.server.answer("$SEARCHES/s/download", RequestError(RequestProblem.ALREADY_DECIDED))
            requests.server.statuses["$SEARCHES/s/download"] = HttpStatusCode.Conflict
            val finished = mutableListOf<String?>()
            requests.chooseRelease({ finished += it }) { models ->
                val list = models.awaitModel<RequestReleasesModel> { it.releases?.best != null }.releases.shouldNotBeNull()
                list.onDownload(list.best.shouldNotBeNull(), null, false)
                models
                    .awaitModel<RequestReleasesModel> { it.releases?.error != null }
                    .releases
                    ?.error shouldBe "Somebody else has already decided about this request."
                finished.shouldBeEmpty()
                requests.server.statuses -= "$SEARCHES/s/download"
                requests.server.answer("$SEARCHES/s/download", startedDownload)
                list.onDownload(list.best, null, false)
                models.awaitModel<RequestReleasesModel> { finished.isNotEmpty() }
            }
            finished shouldBe listOf("Download added. The request is approved as soon as it starts.")
        }

        test("the server only stops looking after a question, and says so") {
            val requests = FakeRequests()
            val path = "$REQUESTS/stop"
            requests.server.answer(path, RequestsResult())
            val searching = request(kind = MediaKind.TV, title = "The Bear", progress = RequestProgress.NOT_FOUND_YET, due = 10, here = 4)
            requests.active(toReview(searching, RequestState.APPROVED, isGranted = true, canStop = true, libraryName = "Shows"))
            requests.review { models ->
                models.awaitModel<RequestsToReviewModel>().onFilter(RequestFilter.ACTIVE)
                val row = models.row()
                row.menu shouldBe listOf(RequestAction.STOP_LOOKING)
                row.asked.endsWith(" · Shows") shouldBe true
                row.onAction(RequestAction.STOP_LOOKING)
                val question = models.awaitModel<RequestsToReviewModel> { it.question != null }.question.shouldNotBeNull()
                question.title shouldBe "Stop looking for \"The Bear\"?"
                delay(1.seconds)
                requests.server.count(HttpMethod.Post, path) shouldBe 0
                question.onConfirm()
                val told = models.awaitModel<RequestsToReviewModel> { it.feedback.message != null }
                told.question.shouldBeNull()
                told.feedback.message shouldBe "The server doesn't look for the rest anymore."

                requests.server.answer(path, RequestsResult(mapOf(1 to RequestProblem.ALREADY_DECIDED)))
                models.row { !it.isBusy }.onAction(RequestAction.STOP_LOOKING)
                models
                    .awaitModel<RequestsToReviewModel> { it.question != null }
                    .question
                    ?.onConfirm
                    ?.invoke()
                models
                    .awaitModel<RequestsToReviewModel> { it.feedback.message?.startsWith("The server can't") == true }
                    .feedback.message shouldBe "The server can't stop looking for it right now."
            }
        }

        test("two approvals for the same title become one row") {
            val requests = FakeRequests()
            requests.server.answer("$REQUESTS/approve", RequestsResult())
            requests.open(toReview(request(1)))
            requests.review { models ->
                val first = models.row()
                requests.open()
                first.onAction(RequestAction.APPROVE)
                models.row { it.status != null && !it.isBusy }
                val searching = request(1, progress = RequestProgress.SEARCHING)
                requests.rows = mapOf(
                    "OPEN" to listOf(toReview(request(2, "wire:movie:1"), requesters = listOf(ben))),
                    "ACTIVE" to listOf(toReview(searching, RequestState.STARTING, isGranted = true)),
                )
                models
                    .awaitModel<RequestsToReviewModel> { model -> model.requests?.any { it.key == 2 } == true }
                    .requests
                    ?.last()
                    ?.onAction
                    ?.invoke(RequestAction.APPROVE)
                val both = toReview(searching, RequestState.STARTING, null, listOf(anna, ben), isGranted = true, ids = setOf(1, 2))
                requests.active(both)
                delay(20.seconds)
                models.awaitModel<RequestsToReviewModel>().requests?.map { it.key } shouldBe listOf(1)
            }
        }

        test("the list doesn't ask for approved requests that are finished") {
            val requests = FakeRequests()
            requests.server.answer("$REQUESTS/approve", RequestsResult())
            requests.open(toReview(request()))
            requests.review { models ->
                val open = models.row()
                requests.open()
                requests.active(toReview(request(progress = RequestProgress.READY), RequestState.AVAILABLE, isGranted = true))
                open.onAction(RequestAction.APPROVE)
                models.row { it.status?.text == "Approved" }
                delay(20.seconds)
                val asked = requests.server.count(HttpMethod.Get, "$REQUESTS/all")
                delay(90.seconds)
                requests.server.count(HttpMethod.Get, "$REQUESTS/all") shouldBe asked
            }
        }

        test("a denial that didn't work for everybody says so") {
            val requests = FakeRequests()
            requests.open(toReview(request(), requesters = listOf(anna, ben), ids = setOf(1, 2)))
            requests.server.answer("$REQUESTS/deny", RequestsResult(mapOf(2 to RequestProblem.DOWNLOAD_STARTED)))
            requests.review { models ->
                models.row().onAction(RequestAction.DENY)
                models
                    .awaitModel<RequestsToReviewModel> { it.denial != null }
                    .denial
                    ?.onDeny
                    ?.invoke()
                models.awaitModel<RequestsToReviewModel> { it.denial == null && it.feedback.message != null }.feedback.message shouldBe
                    "Only some of the requests were denied. " +
                    "The download has already started. Remove it in Downloads if you don't want it."
            }
        }

        test("nothing can be approved for a library that nobody who asked can use") {
            val requests = FakeRequests()
            val item = toReview(request(kind = MediaKind.TV))
            requests.open(item)
            val hidden =
                RequestLibrary(DownloadLibrary(LibraryId("a"), "Hidden", MediaKind.TV, isSetUp = true), withoutAccess = listOf(anna))
            requests.server.answer("$REQUESTS/1/review", RequestReview(item, listOf(hidden), LibraryId("a"), missingCount = 3))
            requests.review { models ->
                models.row().onAction(RequestAction.OPTIONS)
                val review = models.awaitModel<RequestsToReviewModel> { it.review?.summary != null }.review.shouldNotBeNull()
                review.canApprove shouldBe false
                review.notes shouldBe listOf("Anna can't use this library. That request stays open.")
            }
        }

        test("rows say what they are, and only offer what is possible") {
            fun row(
                item: RequestToReview,
                filter: RequestFilter = RequestFilter.ACTIVE,
            ) = item.toRow(filter)
            val loading = toReview(request(progress = RequestProgress.DOWNLOADING), RequestState.APPROVED, isGranted = true)
            row(loading).buttons.shouldBeEmpty()
            row(loading).menu.shouldBeEmpty()
            val full = toReview(request(progress = RequestProgress.PROBLEM), RequestState.STARTING, RequestIssue.NO_SPACE, isGranted = true)
            row(full).menu shouldBe listOf(RequestAction.OPTIONS)
            row(full).isIssueExpected shouldBe false
            val withdrawn = toReview(request(progress = RequestProgress.ENDED), RequestState.WITHDRAWN)
            row(withdrawn, RequestFilter.DONE).status?.text shouldBe "Withdrawn"
            val upcoming = request(kind = MediaKind.TV, progress = RequestProgress.READY, due = 3, here = 3, upcoming = 1)
            row(toReview(upcoming, RequestState.AVAILABLE, RequestIssue.NOT_RELEASED), RequestFilter.DONE).run {
                issue.shouldBeNull()
                status?.text shouldBe "3 episodes · 1 more hasn't aired yet"
            }
        }

        test("releases of another season are never shown for the selected one") {
            val requests = FakeRequests()
            requests.targets(RequestedSeason(1, missingCount = 8), RequestedSeason(2, missingCount = 10))
            requests.server.answer(SEARCHES, search(release("best")))
            requests.server.answer("$SEARCHES/s/download", startedDownload)
            requests.chooseRelease({}) { models ->
                val first = models.awaitModel<RequestReleasesModel> { it.releases?.best != null }
                requests.targets(RequestedSeason(1, loadingCount = 8), RequestedSeason(2, missingCount = 10))
                first.releases?.run { onDownload(best.shouldNotBeNull(), null, false) }
                val added = models.awaitModel<RequestReleasesModel> { it.hasAdded && it.seasons.first().text == "added" }
                added.releases.shouldNotBeNull()
                requests.server.statuses["$REQUESTS/target"] = HttpStatusCode.BadGateway
                added.onSelectSeason(2)
                val failed = models.awaitModel<RequestReleasesModel> { it.failure != null }
                failed.seasons.single { it.isSelected }.number shouldBe 2
                failed.releases.shouldBeNull()
                requests.server.statuses -= "$REQUESTS/target"
                failed.onRetry()
                models.awaitModel<RequestReleasesModel> { it.failure == null && it.releases?.best != null }
            }
        }

        test("missing file names are told with the way to set them up, for those who can") {
            val requests = FakeRequests()
            requests.server.answer("$REQUESTS/target", RequestError(RequestProblem.NOT_REQUESTABLE, RequestIssue.LIBRARY_NOT_SET_UP))
            requests.server.statuses["$REQUESTS/target"] = HttpStatusCode.Conflict
            val events = mutableListOf<String>()

            suspend fun openWith(vararg permissions: Permission): RequestReleasesModel {
                val client = requests.client(*permissions)
                val presenter = RequestReleasesPresenter(client, ReleaseListPresenter(client))
                val props = RequestReleasesProps(
                    ids = setOf(1),
                    title = "Dune",
                    onClose = { events += "closed" },
                    onSetUpFileNames = { events += "opened" },
                )
                lateinit var failed: RequestReleasesModel
                present({ presenter.model(props) }) { models ->
                    failed = models.awaitModel { it.failure != null }
                    failed.onSetUpFileNames?.invoke()
                }
                failed.failure shouldBe "Set up file names for this library first."
                return failed
            }
            openWith(Permission.ManageTorrents).onSetUpFileNames.shouldBeNull()
            events.shouldBeEmpty()
            openWith(Permission.ManageTorrents, Permission.ConfigureSystem)
            events shouldBe listOf("closed", "opened")
        }

        test("the server can look for the rest already") {
            val requests = FakeRequests()
            requests.targets(RequestedSeason(1, missingCount = 8), RequestedSeason(2, missingCount = 10))
            requests.server.answer(SEARCHES, search(release("best")))
            requests.server.answer("$SEARCHES/s/download", startedDownload)
            requests.server.answer("$REQUESTS/approve", RequestsResult(mapOf(1 to RequestProblem.ALREADY_DECIDED)))
            requests.server.answer("$REQUESTS/1/review", RequestReview(toReview(request(), RequestState.DENIED)))
            val finished = mutableListOf<String?>()
            requests.chooseRelease({ finished += it }) { models ->
                models.awaitModel<RequestReleasesModel> { it.releases?.best != null }.releases?.run {
                    onDownload(best.shouldNotBeNull(), null, false)
                }
                models
                    .awaitModel<RequestReleasesModel> { it.onFindRest != null }
                    .onFindRest
                    ?.invoke()
                val refused = models.awaitModel<RequestReleasesModel> { it.error != null }
                refused.error shouldBe "Somebody else has already decided about this request."
                finished.shouldBeEmpty()
                val granted = toReview(request(), RequestState.APPROVED, isGranted = true)
                requests.server.answer("$REQUESTS/1/review", RequestReview(granted))
                models
                    .awaitModel<RequestReleasesModel> { !it.isBusy && it.onFindRest != null }
                    .onFindRest
                    ?.invoke()
                models.awaitModel<RequestReleasesModel> { finished.isNotEmpty() }
            }
            finished shouldBe listOf("The server looks for the rest.")
        }

        test("an approval of several rows that only worked for some of the users says so") {
            val requests = FakeRequests()
            requests.open(toReview(request(1), requesters = listOf(anna, ben), ids = setOf(1, 2)), toReview(request(3)))
            requests.server.answer("$REQUESTS/approve", RequestsResult(mapOf(2 to RequestProblem.NO_LIBRARY)))
            requests.review { models ->
                models
                    .awaitModel<RequestsToReviewModel> { it.approveAll != null }
                    .approveAll
                    .shouldNotBeNull()
                    .onApprove()
                models.awaitModel<RequestsToReviewModel> { it.feedback.message != null }.feedback.message shouldBe
                    "Only some of the requests were approved."
            }
        }

        test("stopping that didn't work for everybody says so") {
            val requests = FakeRequests()
            requests.server.answer("$REQUESTS/stop", RequestsResult(mapOf(2 to RequestProblem.DOWNLOAD_STARTED)))
            val searching = request(kind = MediaKind.TV, title = "The Bear", progress = RequestProgress.NOT_FOUND_YET, due = 10, here = 4)
            requests.active(
                toReview(
                    request = searching,
                    state = RequestState.APPROVED,
                    requesters = listOf(anna, ben),
                    isGranted = true,
                    ids = setOf(1, 2),
                    canStop = true,
                ),
            )
            requests.review { models ->
                models.awaitModel<RequestsToReviewModel>().onFilter(RequestFilter.ACTIVE)
                models.row().onAction(RequestAction.STOP_LOOKING)
                models
                    .awaitModel<RequestsToReviewModel> { it.question != null }
                    .question
                    ?.onConfirm
                    ?.invoke()
                models.awaitModel<RequestsToReviewModel> { it.feedback.message != null }.feedback.message shouldBe
                    "It was only stopped for some of the requests. " +
                    "The download has already started. Remove it in Downloads if you don't want it."
            }
        }
    })
