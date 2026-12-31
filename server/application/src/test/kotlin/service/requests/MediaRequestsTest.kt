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
package anystream.service.requests

import anystream.acquisition.AcquisitionException
import anystream.acquisition.wanted.RequestChoiceException
import anystream.db.ACQUISITION_TIME
import anystream.db.TEST_PROFILE
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindPooledTestDatabase
import anystream.db.createMediaRequest
import anystream.models.AcquisitionState
import anystream.models.MediaKind
import anystream.models.MediaRequestRow
import anystream.models.MetadataId
import anystream.models.QualityProfileId
import anystream.models.RequestFilter
import anystream.models.RequestIssue
import anystream.models.RequestMode
import anystream.models.RequestNews
import anystream.models.RequestProblem
import anystream.models.RequestProgress
import anystream.models.RequestScope
import anystream.models.RequestState
import anystream.models.UserId
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AcquisitionTarget
import anystream.models.api.ApproveRequestsBody
import anystream.models.api.DenyRequestsBody
import anystream.models.api.Notification
import anystream.models.api.RequestTargetBody
import anystream.models.api.SeenRequestsBody
import anystream.models.api.StopRequestsBody
import anystream.routes.RequestException
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.mockk.coEvery
import io.mockk.coVerify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private suspend fun problemOf(action: suspend () -> Unit): RequestProblem = shouldThrow<RequestException> { action() }.problem

class MediaRequestsTest :
    FunSpec({
        val db by bindPooledTestDatabase()
        val fs by bindFileSystem()
        val fixture by bindForTest({ RequestFixture(db, fs, ACQUISITION_TIME) }, { it.close() })
        val admin = UserId("admin")
        val lea = UserId("lea")
        val tom = UserId("tom")

        beforeTest {
            with(fixture) {
                addUser("admin")
                addUser("lea")
                addUser("tom")
                setUp()
            }
        }

        suspend fun approve(
            vararg ids: Int,
            change: suspend (ApproveRequestsBody) -> ApproveRequestsBody = { it },
        ) = fixture.requests.approve(change(ApproveRequestsBody(ids.toSet())), fixture.requester(admin)).failures

        suspend fun deny(
            vararg ids: Int,
            reason: String? = null,
        ) = fixture.requests.deny(DenyRequestsBody(ids.toSet(), reason), fixture.requester(admin)).failures

        suspend fun awaitGrant(id: Int): MediaRequestRow {
            eventually(10.seconds) {
                val row = fixture.stored(id)
                row.appliedAt.shouldNotBeNull()
                row.appliedAt shouldBe row.grantedAt
            }
            // It's looked at once more, and others leave it out until then.
            fixture.awaitBackground()
            return fixture.stored(id)
        }

        context("asking") {
            test("somebody has to approve it, and nothing is prepared before") {
                with(fixture) {
                    val created = ask(lea, offerMovie(1))
                    created.isNew shouldBe true
                    created.request.run {
                        progress shouldBe RequestProgress.WAITING_FOR_APPROVAL
                        title shouldBe "Movie 1"
                        metadataId.shouldBeNull()
                        canWithdraw shouldBe true
                        isActive shouldBe true
                        isPromised shouldBe false
                    }
                    stored(created.request.id).run {
                        state shouldBe RequestState.OPEN
                        needsApproval shouldBe true
                        grantedAt.shouldBeNull()
                    }
                    eventually(5.seconds) { waiting.map { it.id } shouldBe listOf(created.request.id) }
                    metadata.findByRemoteId("tmdb:movie:1").shouldBeNull()
                    coVerify(exactly = 0) { downloads.prepare(any(), any(), any(), any()) }
                    eventually(5.seconds) {
                        events shouldContain Notification.RequestsChanged(lea)
                        events shouldContain Notification.RequestsToReviewChanged
                    }
                }
            }

            test("the server says yes by itself with Auto download") {
                with(fixture) {
                    useMode(RequestMode.AUTOMATIC)
                    val created = ask(lea, offerMovie(1))
                    created.request.progress shouldBe RequestProgress.SEARCHING
                    awaitGrant(created.request.id).run {
                        state shouldBe RequestState.STARTING
                        needsApproval shouldBe false
                        decidedBy.shouldBeNull()
                        versionId.shouldNotBeNull()
                    }
                    waiting.shouldBeEmpty()
                }
            }

            test("whoever manages downloads doesn't have to ask anybody") {
                with(fixture) {
                    val created = ask(admin, offerMovie(1), canApprove = true)
                    awaitGrant(created.request.id).run {
                        state shouldBe RequestState.STARTING
                        needsApproval shouldBe false
                        decidedBy shouldBe admin
                    }
                    waiting.shouldBeEmpty()
                }
            }

            test("the latest season unless somebody wants all episodes") {
                with(fixture) {
                    val show = offerShow(1, mapOf(0 to 2, 1 to 3, 2 to 2, 3 to 2)) { season, _ ->
                        now + (
                            if (season ==
                                3
                            ) {
                                90
                            } else {
                                -90
                            }
                        ).days
                    }
                    ask(lea, show).request.season shouldBe 2
                    ask(tom, show, RequestScope.LATEST_SEASON).request.season shouldBe 2
                    ask(lea, show, RequestScope.ALL_EPISODES).run {
                        isNew shouldBe true
                        request.season.shouldBeNull()
                    }
                }
            }

            test("the same again is the one from before") {
                with(fixture) {
                    val show = offerShow(1, mapOf(1 to 2, 2 to 2))
                    val all = ask(lea, show, RequestScope.ALL_EPISODES)
                    ask(lea, show, RequestScope.ALL_EPISODES).run {
                        isNew shouldBe false
                        request.id shouldBe all.request.id
                    }
                    // It's a part of what was asked for.
                    ask(lea, show).request.id shouldBe all.request.id
                    ask(tom, show).isNew shouldBe true
                }
            }

            test("not without a client, a site or a library that the user can use") {
                with(fixture) {
                    val movie = offerMovie(1)
                    hasClient = false
                    problemOf { ask(lea, movie) } shouldBe RequestProblem.NOT_REQUESTABLE
                    hasClient = true
                    hasSite = false
                    problemOf { ask(lea, movie) } shouldBe RequestProblem.NOT_REQUESTABLE
                    hasSite = true
                    limit(lea, setOf(shows()))
                    problemOf { ask(lea, movie) } shouldBe RequestProblem.NOT_REQUESTABLE
                    problemOf { ask(lea, offerShow(2, mapOf(0 to 3))) } shouldBe RequestProblem.NOT_REQUESTABLE
                    dao.findByTitle(movie, null).shouldBeEmpty()
                }
            }

            test("a title above the age of the user doesn't exist for them") {
                with(fixture) {
                    limit(lea, maxAge = 12)
                    problemOf { ask(lea, offerMovie(1, minAge = 18)) } shouldBe RequestProblem.TITLE_NOT_FOUND
                    problemOf { ask(lea, offerMovie(2, minAge = null)) } shouldBe RequestProblem.TITLE_NOT_FOUND
                    problemOf { ask(lea, "tmdb:movie:404") } shouldBe RequestProblem.TITLE_NOT_FOUND
                    ask(lea, offerMovie(3, minAge = 12)).isNew shouldBe true
                }
            }

            test("the provider doesn't answer") {
                with(fixture) {
                    coEvery { lookup.findTitle(any(), any()) } throws AcquisitionException(AcquisitionProblem.PROVIDER_UNREACHABLE)
                    problemOf { ask(lea, "tmdb:movie:1") } shouldBe RequestProblem.PROVIDER_UNREACHABLE
                }
            }

            test("what is here already isn't requested, unless more is coming") {
                with(fixture) {
                    addMovie("movie")
                    addFile("movie")
                    problemOf { ask(lea, "tmdb:movie:movie") } shouldBe RequestProblem.ALREADY_HERE
                    addShow("show")
                    listOf("show-s2e1", "show-s2e2").forEach { addFile(it, "show") }
                    problemOf { ask(lea, "tmdb:tv:show") } shouldBe RequestProblem.ALREADY_HERE
                    airsAt("show-s2e2", now + 7.days)
                    db.execute("DELETE FROM media_link WHERE metadata_id = 'show-s2e2'")
                    ask(lea, "tmdb:tv:show").request.run {
                        hereCount shouldBe 1
                        upcomingCount shouldBe 1
                        progress shouldBe RequestProgress.WAITING_FOR_APPROVAL
                    }
                }
            }

            test("a library that the user can't use changes nothing about the answer") {
                with(fixture) {
                    val hidden = library.addDirectory(MediaKind.MOVIE)
                    limit(lea, setOf(movies(), shows()))
                    addMovie("hidden")
                    addFile("hidden", directory = hidden)
                    val present = ask(lea, "tmdb:movie:hidden").request
                    val other = ask(lea, offerMovie(2)).request
                    // Somebody else has asked for it.
                    ask(tom, offerMovie(3))
                    val asked = ask(lea, offerMovie(3)).request
                    listOf(present, asked).forEach {
                        it.metadataId.shouldBeNull()
                        it.progress shouldBe other.progress
                        it.canPlay shouldBe false
                        it.dueCount shouldBe 0
                        it.availableAt shouldBe other.availableAt
                        it.canWithdraw shouldBe other.canWithdraw
                        it.isPromised shouldBe other.isPromised
                    }
                    // Others can play it.
                    problemOf { ask(tom, "tmdb:movie:hidden") } shouldBe RequestProblem.ALREADY_HERE
                }
            }

            test("nobody has to be asked about what is loading already") {
                with(fixture) {
                    val movie = addMovie("movie")
                    val version = want(movie, movies())
                    load(createMediaRequest(lea).copy(versionId = version.id), listOf("movie"))
                    val created = ask(lea, "tmdb:movie:movie").request
                    created.progress shouldBe RequestProgress.DOWNLOADING
                    stored(created.id).run {
                        state shouldBe RequestState.APPROVED
                        needsApproval shouldBe false
                        grantedAt.shouldBeNull()
                        news.shouldBeNull()
                    }
                    waiting.shouldBeEmpty()
                }
            }

            test("enough for a day, also when they were withdrawn") {
                with(fixture) {
                    repeat(20) { index ->
                        val id = ask(lea, offerMovie(index)).request.id
                        if (index % 2 == 0) requests.withdraw(id, lea)
                    }
                    problemOf { ask(lea, offerMovie(20)) } shouldBe RequestProblem.TOO_MANY
                    ask(tom, offerMovie(20)).isNew shouldBe true
                    ask(lea, offerMovie(21), canApprove = true).isNew shouldBe true
                    now += 25.hours
                    ask(lea, offerMovie(22)).isNew shouldBe true
                }
            }
        }

        context("something was deleted earlier") {
            suspend fun RequestFixture.addDeleted() {
                addMovie("movie")
                addFile("movie", at = now - 9.days)
                // Removed by somebody in the app.
                db.execute("UPDATE media_link SET missing_since = 1 WHERE metadata_id = 'movie'")
                db.execute("DELETE FROM media_link WHERE metadata_id = 'movie'")
                db.execute("INSERT INTO deleted_title (metadata_id, deleted_at) VALUES ('movie', '2026-12-20T00:00:00Z')")
            }

            test("Auto download asks somebody first, also after a restart and another mode") {
                with(fixture) {
                    useMode(RequestMode.AUTOMATIC)
                    addDeleted()
                    val id = ask(lea, "tmdb:movie:movie").request.run {
                        progress shouldBe RequestProgress.WAITING_FOR_APPROVAL
                        id
                    }

                    suspend fun checkWaits() =
                        stored(id).run {
                            state shouldBe RequestState.OPEN
                            issue shouldBe RequestIssue.WAS_DELETED
                            needsApproval shouldBe true
                            grantedAt.shouldBeNull()
                        }
                    checkWaits()
                    eventually(5.seconds) { waiting.map { it.id } shouldBe listOf(id) }
                    lookAtAll()
                    now += 1.hours
                    useMode(RequestMode.APPROVE)
                    lookAtAll()
                    useMode(RequestMode.AUTOMATIC)
                    lookAtAll()
                    checkWaits()
                    coVerify(exactly = 0) { downloads.grant(any()) }
                    reviews.review(id, requester(admin)).goneCount shouldBe 1

                    // Then it comes back.
                    approve(id).shouldBeEmpty()
                    awaitGrant(id).state shouldBe RequestState.STARTING
                }
            }

            test("others go on by themselves") {
                with(fixture) {
                    useMode(RequestMode.AUTOMATIC)
                    addDeleted()
                    ask(lea, "tmdb:movie:movie")
                    awaitGrant(ask(lea, offerMovie(2)).request.id).state shouldBe RequestState.STARTING
                }
            }

            test("whoever manages downloads decides it alone") {
                with(fixture) {
                    addDeleted()
                    awaitGrant(ask(admin, "tmdb:movie:movie", canApprove = true).request.id).state shouldBe RequestState.STARTING
                }
            }

            test("it was found out only while it's prepared") {
                with(fixture) {
                    useMode(RequestMode.AUTOMATIC)
                    addMovie("movie")
                    // Nothing is prepared as long as somebody holds the lock of the first request.
                    val id = locks.withLocks(listOf(1)) {
                        val id = ask(lea, "tmdb:movie:movie").request.id
                        db.execute("INSERT INTO deleted_title (metadata_id, deleted_at) VALUES ('movie', '2026-12-20T00:00:00Z')")
                        id
                    }
                    eventually(10.seconds) { stored(id).state shouldBe RequestState.OPEN }
                    stored(id).run {
                        issue shouldBe RequestIssue.WAS_DELETED
                        needsApproval shouldBe true
                        grantedAt.shouldBeNull()
                    }
                    eventually(5.seconds) { waiting.map { it.id } shouldBe listOf(id) }
                }
            }
        }

        context("deciding") {
            test("approving prepares and grants it, and is only told once a download has started") {
                with(fixture) {
                    val id = ask(lea, offerMovie(1)).request.id
                    approve(id).shouldBeEmpty()
                    val granted = awaitGrant(id)
                    granted.state shouldBe RequestState.STARTING
                    granted.decidedBy shouldBe admin
                    granted.news.shouldBeNull()
                    wanted.findVersion(granted.versionId!!)?.isMonitored shouldBe false
                    load(granted, listOf(granted.metadataId!!.value))
                    follower.look(id)
                    stored(id).run {
                        state shouldBe RequestState.APPROVED
                        news shouldBe RequestNews.APPROVED
                    }
                }
            }

            test("two approvers at once, one of them is told that it's decided") {
                with(fixture) {
                    val id = ask(lea, offerMovie(1)).request.id
                    val results = coroutineScope { List(8) { async { approve(id) } }.awaitAll() }
                    results.count { it.isEmpty() } shouldBe 1
                    results.flatMap { it.values }.distinct() shouldBe listOf(RequestProblem.ALREADY_DECIDED)
                    awaitGrant(id)
                    approve(id) shouldBe mapOf(id to RequestProblem.ALREADY_DECIDED)
                }
            }

            test("approving and denying at once never grants a denied one") {
                with(fixture) {
                    repeat(12) { index ->
                        val id = ask(lea, offerMovie(index)).request.id
                        val (approved, denied) = coroutineScope {
                            listOf(async { approve(id) }, async { deny(id, reason = "No") }).awaitAll()
                        }
                        // Saying no also counts after a yes, as nothing is loading.
                        denied.shouldBeEmpty()
                        if (approved.isNotEmpty()) approved shouldBe mapOf(id to RequestProblem.ALREADY_DECIDED)
                        follower.look(id)
                        locks.withLocks(listOf(id)) { }
                        stored(id).run {
                            state shouldBe RequestState.DENIED
                            grantedAt.shouldBeNull()
                            appliedAt.shouldBeNull()
                        }
                    }
                }
            }

            test("denied while its title is still being added, so nothing of it is granted") {
                with(fixture) {
                    val isImporting = CompletableDeferred<Unit>()
                    val go = CompletableDeferred<Unit>()
                    beforeImport = {
                        isImporting.complete(Unit)
                        go.await()
                    }
                    val id = ask(lea, offerMovie(1)).request.id
                    approve(id).shouldBeEmpty()
                    isImporting.await()
                    // It doesn't wait for the slow provider.
                    deny(id, reason = " Too long ").shouldBeEmpty()
                    go.complete(Unit)
                    locks.withLocks(listOf(id)) { }
                    lookAtAll()
                    stored(id).run {
                        state shouldBe RequestState.DENIED
                        answer shouldBe "Too long"
                        news shouldBe RequestNews.DENIED
                        grantedAt.shouldBeNull()
                    }
                    requests.findOwn(id, requester(lea))?.answer shouldBe "Too long"
                }
            }

            test("nobody denies what is loading") {
                with(fixture) {
                    val id = ask(lea, offerMovie(1)).request.id
                    approve(id)
                    val granted = awaitGrant(id)
                    load(granted, listOf(granted.metadataId!!.value), AcquisitionState.SENDING)
                    deny(id) shouldBe mapOf(id to RequestProblem.DOWNLOAD_STARTED)
                    problemOf { requests.withdraw(id, lea) } shouldBe RequestProblem.DOWNLOAD_STARTED
                    stored(id).state shouldBe RequestState.STARTING
                }
            }

            test("the mode only counts for new ones") {
                with(fixture) {
                    val id = ask(lea, offerMovie(1)).request.id
                    useMode(RequestMode.AUTOMATIC)
                    lookAtAll()
                    stored(id).state shouldBe RequestState.OPEN
                    val other = ask(lea, offerMovie(2)).request.id
                    useMode(RequestMode.APPROVE)
                    awaitGrant(other).state shouldBe RequestState.STARTING
                }
            }

            test("access that was taken away meanwhile") {
                with(fixture) {
                    val tooOld = ask(lea, offerMovie(1, minAge = 16)).request.id
                    val noLibrary = ask(tom, offerMovie(2)).request.id
                    limit(lea, maxAge = 12)
                    limit(tom, setOf(shows()))
                    approve(tooOld) shouldBe mapOf(tooOld to RequestProblem.NOT_ALLOWED)
                    stored(tooOld).state shouldBe RequestState.OPEN
                    // It waits for a library.
                    approve(noLibrary).shouldBeEmpty()
                    eventually(10.seconds) { stored(noLibrary).issue shouldBe RequestIssue.NO_LIBRARY }
                    awaitBackground()
                    stored(noLibrary).versionId.shouldBeNull()
                    coVerify(exactly = 0) { downloads.grant(any()) }
                    limit(tom)
                    now += 2.minutes
                    lookAtAll()
                    stored(noLibrary).run {
                        issue.shouldBeNull()
                        appliedAt shouldBe grantedAt
                    }
                }
            }

            test("a movie that was there already isn't approved again") {
                with(fixture) {
                    val id = ask(lea, offerMovie(1)).request.id
                    approve(id)
                    val movie = awaitGrant(id).metadataId!!
                    now += 1.minutes
                    addFile(movie.value)
                    follower.look(id)
                    stored(id).state shouldBe RequestState.AVAILABLE
                    db.execute("DELETE FROM media_link")
                    approve(id) shouldBe mapOf(id to RequestProblem.ALREADY_DECIDED)
                    // Its user can ask again.
                    ask(lea, "tmdb:movie:1").isNew shouldBe true
                }
            }

            test("the others go on when one of them can't") {
                with(fixture) {
                    val first = ask(lea, offerMovie(1)).request.id
                    val second = ask(tom, "tmdb:movie:1").request.id
                    deny(first)
                    approve(first, second, 999) shouldBe
                        mapOf(first to RequestProblem.ALREADY_DECIDED, 999 to RequestProblem.REQUEST_NOT_FOUND)
                    awaitGrant(second)
                }
            }

            test("an approver knows nothing about titles above their age") {
                with(fixture) {
                    val adult = ask(lea, offerMovie(1, minAge = 18)).request.id
                    val child = ask(lea, offerMovie(2, minAge = 6)).request.id
                    limit(admin, maxAge = 12)
                    approve(adult) shouldBe mapOf(adult to RequestProblem.REQUEST_NOT_FOUND)
                    deny(adult) shouldBe mapOf(adult to RequestProblem.REQUEST_NOT_FOUND)
                    problemOf { requests.findTarget(RequestTargetBody(setOf(adult)), requester(admin)) } shouldBe
                        RequestProblem.REQUEST_NOT_FOUND
                    reviews.findAll(RequestFilter.OPEN, requester(admin), cursor = null).requests.flatMap { it.ids } shouldBe listOf(child)
                    reviews.countToReview(requester(admin)) shouldBe 1
                    approve(child).shouldBeEmpty()
                }
            }

            test("each user gets it in a library that they can use") {
                with(fixture) {
                    val other = checkNotNull(library.addDirectory(MediaKind.MOVIE).libraryId)
                    setUp(other)
                    limit(lea, setOf(movies()))
                    limit(tom, setOf(other))
                    val first = ask(lea, offerMovie(1)).request.id
                    val second = ask(tom, "tmdb:movie:1").request.id
                    approve(first, second).shouldBeEmpty()
                    val ofLea = awaitGrant(first)
                    val ofTom = awaitGrant(second)
                    ofLea.versionId shouldNotBe ofTom.versionId
                    wanted.findVersion(ofLea.versionId!!)?.libraryId shouldBe movies()
                    wanted.findVersion(ofTom.versionId!!)?.libraryId shouldBe other
                }
            }

            test("the same library for two users, who are both told") {
                with(fixture) {
                    val first = ask(lea, offerMovie(1)).request.id
                    val second = ask(tom, "tmdb:movie:1").request.id
                    approve(first, second).shouldBeEmpty()
                    val granted = awaitGrant(first)
                    awaitGrant(second).versionId shouldBe granted.versionId
                    load(granted, listOf(granted.metadataId!!.value))
                    lookAtAll(setOf(granted.metadataId!!))
                    dao.findAll(listOf(first, second)).map { it.state }.distinct() shouldBe listOf(RequestState.APPROVED)
                }
            }

            test("a library that was chosen has to be allowed for both") {
                with(fixture) {
                    val other = checkNotNull(library.addDirectory(MediaKind.MOVIE).libraryId)
                    val id = ask(lea, offerMovie(1)).request.id
                    limit(lea, setOf(movies()))
                    approve(id) { ApproveRequestsBody(it.ids, libraryId = other) } shouldBe mapOf(id to RequestProblem.NO_LIBRARY)
                    approve(id) { ApproveRequestsBody(it.ids, libraryId = shows()) } shouldBe mapOf(id to RequestProblem.NO_LIBRARY)
                    limit(lea)
                    limit(admin, setOf(movies()))
                    approve(id) { ApproveRequestsBody(it.ids, libraryId = other) } shouldBe mapOf(id to RequestProblem.NO_LIBRARY)
                    limit(admin)
                    approve(id) { ApproveRequestsBody(it.ids, libraryId = other) }.shouldBeEmpty()
                    wanted.findVersion(awaitGrant(id).versionId!!)?.libraryId shouldBe other
                }
            }

            test("stopping the rest only once something is here") {
                with(fixture) {
                    addShow("show")
                    val id = ask(lea, "tmdb:tv:show").request.id
                    approve(id)
                    awaitGrant(id)

                    suspend fun stop() = requests.stop(StopRequestsBody(setOf(id)), requester(admin)).failures
                    stop() shouldBe mapOf(id to RequestProblem.ALREADY_DECIDED)
                    now += 1.hours
                    addFile("show-s2e1", "show")
                    follower.look(id)
                    deny(id) shouldBe mapOf(id to RequestProblem.DOWNLOAD_STARTED)
                    stop().shouldBeEmpty()
                    stored(id).run {
                        state shouldBe RequestState.AVAILABLE
                        grantedAt.shouldBeNull()
                    }
                    requests.findOwn(id, requester(lea))?.run { progress to isActive } shouldBe (RequestProgress.INCOMPLETE to false)
                }
            }
        }

        context("choosing a release by hand") {
            test("the target of a movie, without deciding anything") {
                with(fixture) {
                    val id = ask(lea, offerMovie(1)).request.id
                    val target = requests.findTarget(RequestTargetBody(setOf(id)), requester(admin))
                    val row = stored(id)
                    row.state shouldBe RequestState.OPEN
                    row.grantedAt.shouldBeNull()
                    target.target.metadataId shouldBe row.metadataId
                    target.target.versionId shouldBe row.versionId
                    target.target.libraryId shouldBe movies()
                    target.seasons.shouldBeEmpty()
                    follower.look(id)
                    stored(id).state shouldBe RequestState.OPEN
                }
            }

            test("the real reason is told when the library has no file names") {
                with(fixture) {
                    db.execute("DELETE FROM library_import")
                    val id = ask(lea, offerMovie(1)).request.id
                    shouldThrow<RequestException> { requests.findTarget(RequestTargetBody(setOf(id)), requester(admin)) }.run {
                        problem shouldBe RequestProblem.NOT_REQUESTABLE
                        serverIssue shouldBe RequestIssue.LIBRARY_NOT_SET_UP
                    }
                }
            }

            test("the first season with something missing, and nothing that is here") {
                with(fixture) {
                    addShow("show")
                    listOf("show-s1e1", "show-s1e2", "show-s1e3", "show-s2e1").forEach { addFile(it, "show", at = now - 5.days) }
                    val id = ask(lea, "tmdb:tv:show", RequestScope.ALL_EPISODES).request.id
                    val result = requests.findTarget(RequestTargetBody(setOf(id)), requester(admin))
                    result.seasons.map { listOf(it.number, it.missingCount, it.hereCount) } shouldBe
                        listOf(listOf(1, 0, 3), listOf(2, 1, 1))
                    result.target.metadataId shouldBe MetadataId("show-s2")
                    result.target.episodeIds shouldBe setOf(MetadataId("show-s2e2"))
                    problemOf { requests.findTarget(RequestTargetBody(setOf(id), season = 9), requester(admin)) } shouldBe
                        RequestProblem.TITLE_NOT_FOUND
                }
            }

            test("it's approved right before the download is added, and not when somebody was faster") {
                with(fixture) {
                    val id = ask(lea, offerMovie(1)).request.id
                    val target = requests.findTarget(RequestTargetBody(setOf(id)), requester(admin)).target
                    requests.choose(setOf(id), target, requester(admin)) { exact, ids ->
                        stored(id).state shouldBe RequestState.OPEN
                        ids shouldBe setOf(id)
                        take(id, admin)
                        stored(id).run {
                            state shouldBe RequestState.STARTING
                            grantedAt.shouldBeNull()
                            chosenAt shouldBe now
                            decidedBy shouldBe admin
                        }
                        load(stored(id), listOf(exact.metadataId.value), AcquisitionState.SENDING)
                    }
                    val other = ask(lea, offerMovie(2)).request.id
                    val next = requests.findTarget(RequestTargetBody(setOf(other)), requester(admin)).target
                    problemOf {
                        requests.choose(setOf(other), next, requester(admin)) { _, _ ->
                            deny(other)
                            throw RequestChoiceException(RequestProblem.ALREADY_DECIDED)
                        }
                    } shouldBe RequestProblem.ALREADY_DECIDED
                    stored(other).state shouldBe RequestState.DENIED
                }
            }

            test("the client doesn't take it, so somebody decides again") {
                with(fixture) {
                    val id = ask(lea, offerMovie(1)).request.id
                    val target = requests.findTarget(RequestTargetBody(setOf(id)), requester(admin)).target
                    shouldThrow<AcquisitionException> {
                        requests.choose(setOf(id), target, requester(admin)) { _, _ ->
                            take(id, admin)
                            throw AcquisitionException(AcquisitionProblem.NOT_POSSIBLE_NOW)
                        }
                    }
                    eventually(10.seconds) { stored(id).state shouldBe RequestState.OPEN }
                    stored(id).news.shouldBeNull()
                }
            }

            test("nothing for another title, library or for what is here") {
                with(fixture) {
                    val id = ask(lea, offerMovie(1)).request.id
                    val target = requests.findTarget(RequestTargetBody(setOf(id)), requester(admin)).target
                    val otherMovie = addMovie("other")
                    val otherLibrary = checkNotNull(library.addDirectory(MediaKind.MOVIE).libraryId)

                    suspend fun choose(target: AcquisitionTarget?) =
                        problemOf { requests.choose(setOf(id), target, requester(admin)) { _, _ -> error("Nothing may be loaded") } }
                    choose(AcquisitionTarget(otherMovie)) shouldBe RequestProblem.ALREADY_DECIDED
                    choose(AcquisitionTarget(target.metadataId, libraryId = otherLibrary)) shouldBe RequestProblem.ALREADY_DECIDED
                    choose(null) shouldBe RequestProblem.ALREADY_DECIDED
                    addFile(target.metadataId.value)
                    problemOf {
                        requests.choose(setOf(id), target, requester(admin)) { _, _ -> error("Nothing may be loaded") }
                    } shouldBe RequestProblem.ALREADY_DECIDED
                    stored(id).chosenAt.shouldBeNull()
                }
            }

            test("episodes that have a file aren't downloaded with their season") {
                with(fixture) {
                    addShow("show")
                    addFile("show-s2e1", "show", at = now - 5.days)
                    val id = ask(lea, "tmdb:tv:show").request.id
                    requests.findTarget(RequestTargetBody(setOf(id)), requester(admin))
                    requests.choose(setOf(id), AcquisitionTarget(MetadataId("show-s2")), requester(admin)) { exact, _ ->
                        exact.episodeIds shouldBe setOf(MetadataId("show-s2e2"))
                    }
                }
            }

            test("the only release failed, so somebody decides again and nothing is told") {
                with(fixture) {
                    val id = ask(lea, offerMovie(1)).request.id
                    val target = requests.findTarget(RequestTargetBody(setOf(id)), requester(admin)).target
                    val row = requests.choose(setOf(id), target, requester(admin)) { exact, _ ->
                        take(id, admin)
                        load(stored(id), listOf(exact.metadataId.value), AcquisitionState.SENDING)
                    }
                    follower.look(id)
                    stored(id).state shouldBe RequestState.STARTING
                    update(row.copy(state = AcquisitionState.FAILED))
                    follower.look(id)
                    stored(id).run {
                        state shouldBe RequestState.OPEN
                        issue shouldBe RequestIssue.DOWNLOAD_FAILED
                        news.shouldBeNull()
                    }
                    coVerify(exactly = 0) { downloads.grant(any()) }
                    requests.findOwn(id, requester(lea))?.progress shouldBe RequestProgress.WAITING_FOR_APPROVAL
                }
            }
        }

        context("the own requests") {
            test("only those of the user, without withdrawn ones") {
                with(fixture) {
                    val own = ask(lea, offerMovie(1)).request.id
                    val withdrawn = ask(lea, offerMovie(2)).request.id
                    val other = ask(tom, offerMovie(3)).request.id
                    requests.withdraw(withdrawn, lea)
                    requests.findOwn(requester(lea), cursor = null).requests.map { it.id } shouldBe listOf(own)
                    listOf(withdrawn, other, 999).forEach { requests.findOwn(it, requester(lea)).shouldBeNull() }
                    problemOf { requests.withdraw(other, lea) } shouldBe RequestProblem.REQUEST_NOT_FOUND
                    problemOf { requests.withdraw(withdrawn, lea) } shouldBe RequestProblem.REQUEST_NOT_FOUND
                    stored(other).state shouldBe RequestState.OPEN
                }
            }

            test("in pages, the newest first") {
                with(fixture) {
                    (1..60).forEach { dao.create(createMediaRequest(lea, "tmdb:movie:$it"), dailyLimit = null) }
                    val ids = dao.findActive().map { it.id!! }.sortedDescending()
                    val first = requests.findOwn(requester(lea), cursor = null)
                    first.requests.map { it.id } shouldBe ids.take(50)
                    val second = requests.findOwn(requester(lea), first.nextCursor?.toInt())
                    second.requests.map { it.id } shouldBe ids.drop(50)
                    second.nextCursor.shouldBeNull()
                }
            }

            test("news stay seen on all devices") {
                with(fixture) {
                    val id = ask(lea, offerMovie(1)).request.id
                    deny(id)
                    val news = requests.findOwn(id, requester(lea)).shouldNotBeNull()
                    news.isUnseen shouldBe true
                    requests.markSeen(SeenRequestsBody(setOf(id), news.newsAt!!), tom)
                    requests.findOwn(id, requester(lea))?.isUnseen shouldBe true
                    requests.markSeen(SeenRequestsBody(setOf(id), news.newsAt!!), lea)
                    requests.findOwn(id, requester(lea))?.isUnseen shouldBe false
                }
            }
        }

        context("the list of an approver") {
            test("requests for the same are one, and what was said before is known") {
                with(fixture) {
                    val denied = ask(lea, offerMovie(1)).request.id
                    deny(denied, reason = "Not now")
                    now += 1.minutes
                    val first = ask(lea, offerMovie(1)).request.id
                    val second = ask(tom, "tmdb:movie:1").request.id
                    val other = ask(tom, offerMovie(2)).request.id
                    val open = reviews.findAll(RequestFilter.OPEN, requester(admin), cursor = null).requests
                    open.map { it.ids } shouldBe listOf(setOf(first, second), setOf(other))
                    open.first().run {
                        requesters.map { it.id } shouldBe listOf(lea, tom)
                        earlierAnswer shouldBe "Not now"
                        deniedAt.shouldNotBeNull()
                        state shouldBe RequestState.OPEN
                    }
                    open.last().earlierAnswer.shouldBeNull()
                    reviews.countToReview(requester(admin)) shouldBe 2
                    reviews.findAll(RequestFilter.DONE, requester(admin), cursor = null).requests.map { it.ids } shouldBe
                        listOf(setOf(denied))
                }
            }

            test("what an approval means, with who can't use a library") {
                with(fixture) {
                    val other = checkNotNull(library.addDirectory(MediaKind.MOVIE).libraryId)
                    limit(lea, setOf(movies()))
                    val id = ask(lea, offerMovie(1)).request.id
                    ask(tom, "tmdb:movie:1")
                    reviews.review(id, requester(admin)).run {
                        libraryId shouldBe movies()
                        libraries.associate { it.library.id to it.withoutAccess.map { user -> user.id } } shouldBe
                            mapOf(movies() to emptyList(), other to listOf(lea))
                        missingCount shouldBe 1
                        goneCount shouldBe 0
                        canChooseQuality shouldBe true
                        (missingBytes > 0) shouldBe true
                        freeBytes shouldBe 900_000_000_000
                    }
                    metadata.findByRemoteId("tmdb:movie:1").shouldBeNull()
                    limit(admin, setOf(movies()))
                    problemOf { reviews.review(id, requester(admin), libraryId = other) } shouldBe RequestProblem.NO_LIBRARY
                    problemOf { reviews.review(999, requester(admin)) } shouldBe RequestProblem.REQUEST_NOT_FOUND
                }
            }

            test("the size counts a second version that was prepared, unless it has the same quality") {
                with(fixture) {
                    val movie = addMovie("movie")
                    val id = ask(lea, "tmdb:movie:movie").request.id
                    val first = want(movie, movies())
                    val alone = reviews.review(id, requester(admin)).missingBytes
                    val in4k = QualityProfileId("000000000000000000000002")
                    want(movie, movies(), index = 2) { it.copy(isMonitored = false, followsId = first.id, qualityProfileId = in4k) }
                    (reviews.review(id, requester(admin)).missingBytes > alone) shouldBe true
                    val expected = reviews.review(id, requester(admin), qualityProfileId = in4k).missingBytes
                    val both = reviews.review(id, requester(admin)).missingBytes
                    expected shouldBe both - alone
                }
            }

            test("another quality can still be chosen when the present one is looked for in a second version") {
                with(fixture) {
                    val movie = addMovie("movie")
                    val id = ask(lea, "tmdb:movie:movie").request.id
                    want(movie, movies())
                    val in4k = QualityProfileId("000000000000000000000002")
                    val second = want(movie, movies(), index = 2) { it.copy(isMonitored = true, qualityProfileId = in4k) }
                    coEvery { downloads.canChooseQuality(second.id) } returns false
                    dao.prepare(listOf(id), second.id, now)
                    reviews.review(id, requester(admin)).run {
                        canChooseQuality shouldBe true
                        qualityProfileId shouldBe in4k
                    }
                    reviews.review(id, requester(admin), qualityProfileId = TEST_PROFILE).qualityProfileId shouldBe TEST_PROFILE
                }
            }

            test("what can be done with a request, and where it goes") {
                with(fixture) {
                    addShow("show")
                    val id = ask(lea, "tmdb:tv:show").request.id

                    suspend fun find() = reviews.findAll(RequestFilter.ACTIVE, requester(admin), cursor = null).requests.single()

                    suspend fun check(
                        canDeny: Boolean,
                        canStop: Boolean,
                    ) = find().run { this.canDeny to this.canStop } shouldBe (canDeny to canStop)
                    reviews.findAll(RequestFilter.OPEN, requester(admin), cursor = null).requests.single().run {
                        canDeny shouldBe true
                        canStop shouldBe false
                        libraryName.shouldBeNull()
                    }
                    approve(id)
                    awaitGrant(id)
                    check(canDeny = true, canStop = false)
                    find().libraryName.shouldNotBeNull()
                    now += 1.minutes
                    val download = load(stored(id), listOf("show-s2e1"))
                    follower.look(id)
                    check(canDeny = false, canStop = false)
                    update(download.copy(state = AcquisitionState.FINISHED, importedAt = now))
                    addFile("show-s2e1", "show")
                    follower.look(id)
                    check(canDeny = false, canStop = true)
                }
            }

            test("nobody is named twice") {
                with(fixture) {
                    val movie = offerMovie(1)
                    repeat(2) { deny(ask(lea, movie).request.id) }
                    val row = reviews.findAll(RequestFilter.DONE, requester(admin), cursor = null).requests.single()
                    row.ids.size shouldBe 2
                    row.requesters.map { it.id } shouldBe listOf(lea)
                }
            }

            test("a movie that isn't released yet is only downloaded later") {
                with(fixture) {
                    val id = ask(lea, offerMovie(1, releasedAt = now + 90.days)).request.id
                    reviews.review(id, requester(admin)).run { missingCount to upcomingCount } shouldBe (0 to 1)
                }
            }

            test("the library of the releases that somebody looks at stays") {
                with(fixture) {
                    val other = checkNotNull(library.addDirectory(MediaKind.MOVIE).libraryId)
                    val id = ask(lea, offerMovie(1)).request.id
                    approve(id)
                    awaitGrant(id)
                    val target = requests.findTarget(RequestTargetBody(setOf(id), libraryId = other), requester(admin)).target
                    target.libraryId shouldBe other
                    repeat(2) { follower.look(id) }
                    now += 1.hours
                    follower.look(id)
                    val row = awaitGrant(id)
                    row.versionId shouldBe target.versionId
                    row.libraryId shouldBe other
                }
            }

            test("episodes of a show that the server doesn't have are counted") {
                with(fixture) {
                    val show = offerShow(1, mapOf(1 to 4)) { _, episode -> now + (if (episode > 3) 9 else -9).days }
                    val id = ask(lea, show).request.id
                    reviews.review(id, requester(admin)).run {
                        missingCount shouldBe 3
                        upcomingCount shouldBe 1
                    }
                    coEvery { lookup.findTitle(any(), any()) } throws AcquisitionException(AcquisitionProblem.PROVIDER_UNREACHABLE)
                    reviews.review(id, requester(admin)).missingCount shouldBe 0
                }
            }

            test("those that need somebody come first, and count") {
                with(fixture) {
                    val fine = ask(lea, offerMovie(1)).request.id
                    val stuck = ask(lea, offerMovie(2)).request.id
                    approve(fine)
                    approve(stuck)
                    awaitGrant(fine)
                    awaitGrant(stuck)
                    // The approval can still be looking for its own issue.
                    eventually(10.seconds) {
                        dao.move(listOf(stuck), setOf(RequestState.STARTING), now) { it.copy(issue = RequestIssue.NO_SPACE) }
                        val active = reviews.findAll(RequestFilter.ACTIVE, requester(admin), cursor = null).requests
                        active.map { it.ids } shouldHaveSize 2
                        active.first().ids shouldBe setOf(stuck)
                        active.first().issue shouldBe RequestIssue.NO_SPACE
                        active.first().isGranted shouldBe true
                        reviews.countToReview(requester(admin)) shouldBe 1
                    }
                }
            }
        }
    })
