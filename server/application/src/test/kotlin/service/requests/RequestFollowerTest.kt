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
import anystream.db.ACQUISITION_TIME
import anystream.db.CreateRequestResult
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.MediaRequestDao
import anystream.db.QualityProfileDao
import anystream.db.ReleaseSearchDao
import anystream.db.UserDao
import anystream.db.activeGrant
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindPooledTestDatabase
import anystream.db.createMediaRequest
import anystream.db.createReleaseSearch
import anystream.models.AcquisitionState
import anystream.models.ContentAccess
import anystream.models.MediaKind
import anystream.models.MediaLinkReleaseRow
import anystream.models.MediaRequestRow
import anystream.models.MetadataId
import anystream.models.QualityProfileId
import anystream.models.RefusalReason
import anystream.models.ReleaseOrigin
import anystream.models.ReleaseSearchId
import anystream.models.RequestFilter
import anystream.models.RequestIssue
import anystream.models.RequestNews
import anystream.models.RequestProgress
import anystream.models.RequestState
import anystream.models.SuggestReason
import anystream.models.UserId
import anystream.models.WantedSearchResult
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.AcquisitionProblem
import anystream.models.api.ApproveRequestsBody
import anystream.models.api.LoadingEpisodes
import anystream.models.api.MediaRequest
import anystream.models.api.StopRequestsBody
import anystream.models.api.TitleAcquisition
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private val LEA = UserId("lea")

/** What users see of their requests, and how those change with files and downloads. */
class RequestFollowerTest :
    FunSpec({
        val db by bindPooledTestDatabase()
        val fs by bindFileSystem()
        val fixture by bindForTest({ RequestFixture(db, fs, ACQUISITION_TIME) }, { it.close() })

        beforeTest {
            fixture.addUser(LEA.value)
            fixture.setUp()
        }

        suspend fun RequestFixture.add(request: MediaRequestRow): Int {
            val result = dao.create(request, dailyLimit = null)
            return (result as CreateRequestResult.Created).request.id!!
        }

        /** Somebody has said yes to the movie, and the server looks for it. */
        suspend fun RequestFixture.grantMovie(): MediaRequestRow {
            addMovie("movie")
            val id = add(
                createMediaRequest(LEA, "tmdb:movie:movie").copy(state = RequestState.STARTING, grantedAt = now),
            )
            starts.start(setOf(id))
            return stored(id)
        }

        /** The same for a season of ten episodes, or all of them. */
        suspend fun RequestFixture.grantShow(season: Int? = 1): MediaRequestRow {
            addShow("show", seasons = mapOf(1 to 10, 2 to 2))
            val id = add(
                createMediaRequest(LEA, "tmdb:tv:show").copy(
                    mediaKind = MediaKind.TV,
                    season = season,
                    state = RequestState.STARTING,
                    grantedAt = now,
                ),
            )
            starts.start(setOf(id))
            return stored(id)
        }

        suspend fun RequestFixture.see(
            id: Int,
            access: ContentAccess = ContentAccess.All,
        ): MediaRequest = statuses.find(listOf(stored(id)), access).single()

        /** All of them were searched without a result. */
        suspend fun RequestFixture.setSearched(
            request: MediaRequestRow,
            result: WantedSearchResult = WantedSearchResult(),
        ) {
            items.updateAll(request.versionId!!) { it.copy(lastSearchAt = now, lastResult = result) }
        }

        context("what the user sees") {
            test("a movie from the search until it can be played") {
                with(fixture) {
                    val request = grantMovie()
                    val id = request.id!!
                    see(id).run {
                        progress shouldBe RequestProgress.SEARCHING
                        isPromised shouldBe true
                        dueCount shouldBe 0
                        fraction.shouldBeNull()
                    }
                    now += 1.minutes
                    setSearched(request)
                    see(id).progress shouldBe RequestProgress.NOT_FOUND_YET

                    val download = load(request, listOf("movie"), AcquisitionState.SENDING)
                    see(id).run {
                        progress shouldBe RequestProgress.STARTING
                        canWithdraw shouldBe false
                    }
                    update(download.copy(state = AcquisitionState.CHECKING))
                    see(id).progress shouldBe RequestProgress.STARTING
                    update(download.copy(state = AcquisitionState.DOWNLOADING))
                    progress[MetadataId("movie")] =
                        TitleAcquisition(AcquisitionState.DOWNLOADING, progress = 0.4f, secondsLeft = 90, acquisitionId = download.id)
                    see(id).run {
                        progress shouldBe RequestProgress.DOWNLOADING
                        fraction shouldBe 0.4f
                        secondsLeft shouldBe 90
                        canPlay shouldBe false
                    }
                    update(download.copy(state = AcquisitionState.IMPORTING))
                    see(id).progress shouldBe RequestProgress.IMPORTING
                    // The library doesn't show it yet.
                    update(download.copy(state = AcquisitionState.SEEDING, completedAt = now, importedAt = now))
                    now += 1.minutes
                    see(id).progress shouldBe RequestProgress.IMPORTING
                    addFile("movie")
                    see(id).run {
                        progress shouldBe RequestProgress.READY
                        canPlay shouldBe true
                        metadataId shouldBe MetadataId("movie")
                        fraction.shouldBeNull()
                    }
                }
            }

            test("seven of ten episodes, with a pack and a single one that load") {
                with(fixture) {
                    val request = grantShow()
                    val id = request.id!!
                    (1..5).forEach { addFile("show-s1e$it", "show") }
                    val pack = load(request, listOf("show-s1e6", "show-s1e7", "show-s2e1"), name = "pack")
                    val single = load(request, listOf("show-s1e8"), AcquisitionState.IMPORTING, name = "single")
                    listOf("show-s1e6", "show-s1e7").forEach {
                        progress[MetadataId(it)] = TitleAcquisition(AcquisitionState.DOWNLOADING, 0.5f, 60, pack.id)
                    }
                    progress[MetadataId("show-s1e8")] = TitleAcquisition(AcquisitionState.IMPORTING, 1f, null, single.id)
                    see(id).run {
                        progress shouldBe RequestProgress.IMPORTING
                        hereCount shouldBe 5
                        dueCount shouldBe 10
                        fraction.shouldNotBeNull() shouldBe (0.7f plusOrMinus 0.001f)
                        // Two are loading.
                        secondsLeft.shouldBeNull()
                        canPlay shouldBe true
                    }
                }
            }

            test("something isn't released yet") {
                with(fixture) {
                    val request = grantShow(season = 2)
                    listOf("show-s2e1", "show-s2e2").forEachIndexed { index, episode -> airsAt(episode, now + (index + 3).days) }
                    refresh(MetadataId("show"))
                    see(request.id!!).run {
                        progress shouldBe RequestProgress.NOT_RELEASED
                        upcomingCount shouldBe 2
                        dueCount shouldBe 0
                        availableAt.shouldNotBeNull()
                        isPromised shouldBe true
                    }
                }
            }

            test("downloads are paused") {
                with(fixture) {
                    val request = grantMovie()
                    automation.pause(resumeAt = null, userId = null)
                    see(request.id!!).progress shouldBe RequestProgress.PAUSED
                    follower.look(request.id!!)
                    stored(request.id!!).issue shouldBe RequestIssue.DOWNLOADS_PAUSED
                    automation.resume()
                    see(request.id!!).progress shouldBe RequestProgress.SEARCHING
                    follower.look(request.id!!)
                    stored(request.id!!).issue.shouldBeNull()
                }
            }

            test("a problem never says why") {
                with(fixture) {
                    val request = grantShow()
                    val id = request.id!!
                    freeBytes = 1_000
                    follower.look(id)
                    stored(id).issue shouldBe RequestIssue.NO_SPACE
                    see(id).progress shouldBe RequestProgress.PROBLEM
                    addFile("show-s1e1", "show")
                    see(id).progress shouldBe RequestProgress.INCOMPLETE
                    freeBytes = 900_000_000_000
                    follower.look(id)
                    stored(id).issue.shouldBeNull()
                    see(id).progress shouldBe RequestProgress.SEARCHING
                }
            }

            test("nothing about a library that they can't use") {
                with(fixture) {
                    val request = grantMovie()
                    addFile("movie")
                    val none = ContentAccess(libraryIds = setOf(shows()))
                    see(request.id!!, none).run {
                        canPlay shouldBe false
                        metadataId.shouldBeNull()
                        progress shouldBe RequestProgress.SEARCHING
                    }
                    // Neither when it's out.
                    val upcoming = addMovie("hidden", releasedAt = now + 90.days)
                    want(upcoming, movies())
                    val id = add(createMediaRequest(LEA, "tmdb:movie:hidden").copy(state = RequestState.STARTING, grantedAt = now))
                    dao
                        .findAll(listOf(id))
                        .single()
                        .versionId
                        .shouldBeNull()
                    see(id, none).progress shouldBe RequestProgress.SEARCHING
                }
            }
        }

        context("its states") {
            test("approved once with the first download, then ready with the first file, and told each time") {
                with(fixture) {
                    val id = grantShow().id!!
                    dao.move(listOf(id), setOf(RequestState.STARTING), now) { it }
                    db.execute("UPDATE media_request SET needs_approval = 1")
                    follower.look(id)
                    stored(id).state shouldBe RequestState.STARTING
                    now += 1.minutes
                    val download = load(stored(id), listOf("show-s1e1"))
                    follower.look(id)
                    stored(id).run {
                        state shouldBe RequestState.APPROVED
                        news shouldBe RequestNews.APPROVED
                    }
                    now += 1.minutes
                    update(download.copy(state = AcquisitionState.FINISHED, importedAt = now))
                    addFile("show-s1e1", "show")
                    follower.look(id)
                    val readyAt = now
                    stored(id).run {
                        state shouldBe RequestState.APPROVED
                        news shouldBe RequestNews.READY
                        this.readyAt shouldBe now
                    }
                    now += 1.hours
                    (2..10).forEach { addFile("show-s1e$it", "show") }
                    follower.look(id)
                    stored(id).run {
                        state shouldBe RequestState.AVAILABLE
                        newsAt shouldBe readyAt
                        // Later episodes still come.
                        grantedAt.shouldNotBeNull()
                    }
                }
            }

            test("a movie that is here needs nothing anymore, also when a scan found it") {
                with(fixture) {
                    val id = grantMovie().id!!
                    now += 1.minutes
                    addFile("movie")
                    follower.look(id)
                    stored(id).run {
                        state shouldBe RequestState.AVAILABLE
                        grantedAt.shouldBeNull()
                        news shouldBe RequestNews.READY
                    }
                }
            }

            /** A copy in 4K is wanted, too. */
            suspend fun RequestFixture.grantBoth(): Pair<MediaRequestRow, WantedVersionRow> {
                val movie = addMovie("movie")
                val first = want(movie, movies())
                val second = want(movie, movies(), index = 2) {
                    it.copy(isMonitored = false, followsId = first.id, qualityProfileId = QualityProfileId("000000000000000000000002"))
                }
                val id = add(createMediaRequest(LEA, "tmdb:movie:movie").copy(state = RequestState.STARTING, grantedAt = now))
                starts.start(setOf(id))
                return stored(id).also { it.versionId shouldBe first.id } to second
            }

            suspend fun RequestFixture.isSought(versionId: WantedVersionId): Boolean =
                items.find(versionId, MetadataId("movie")).shouldNotBeNull().requestGrantedAt != null

            suspend fun RequestFixture.addFileOf(versionId: WantedVersionId) {
                val file = addFile("movie")
                MediaLinkReleaseDao(db).save(
                    MediaLinkReleaseRow(file, versionId = versionId, origin = ReleaseOrigin.IMPORTED, importedAt = now),
                )
                refresh(MetadataId("movie"))
            }

            test("a movie whose second version came first is told once, and its own version is still looked for") {
                with(fixture) {
                    val (request, second) = grantBoth()
                    val id = request.id!!
                    now += 1.minutes
                    val download = load(request.copy(versionId = second.id), listOf("movie"))
                    follower.look(id)
                    stored(id).state shouldBe RequestState.APPROVED
                    see(id).run {
                        progress shouldBe RequestProgress.DOWNLOADING
                        canWithdraw shouldBe false
                    }
                    reviews
                        .findAll(RequestFilter.ACTIVE, requester(LEA), cursor = null)
                        .requests
                        .single()
                        .canDeny shouldBe false

                    now += 1.minutes
                    update(download.copy(state = AcquisitionState.FINISHED, completedAt = now, importedAt = now))
                    addFileOf(second.id)
                    follower.look(id)
                    val readyAt = now
                    stored(id).run {
                        state shouldBe RequestState.APPROVED
                        news shouldBe RequestNews.READY
                        this.readyAt shouldBe readyAt
                    }
                    isSought(request.versionId!!) shouldBe true
                    now += 5.minutes
                    follower.look(id)
                    stored(id).issue.shouldBeNull()
                    see(id).progress shouldBe RequestProgress.READY

                    now += 1.hours
                    addFileOf(request.versionId!!)
                    follower.look(id)
                    stored(id).run {
                        state shouldBe RequestState.AVAILABLE
                        grantedAt.shouldBeNull()
                        newsAt shouldBe readyAt
                    }
                    listOf(request.versionId!!, second.id).forEach { isSought(it) shouldBe false }
                }
            }

            test("a movie that is deleted before its own version came is over") {
                with(fixture) {
                    val (request, second) = grantBoth()
                    val id = request.id!!
                    now += 1.minutes
                    addFileOf(second.id)
                    follower.look(id)
                    follower.look(id)
                    stored(id).readyAt.shouldNotBeNull()
                    isSought(request.versionId!!) shouldBe true

                    now += 1.hours
                    val file = MediaLinkDao(db).findByMetadataId(MetadataId("movie"), ContentAccess.All).single()
                    MediaLinkDao(db).deleteById(file.id)
                    refresh(MetadataId("movie"))
                    isSought(request.versionId!!) shouldBe false
                    follower.look(id)
                    now += 59.minutes
                    follower.look(id)
                    stored(id).state shouldBe RequestState.STARTING
                    now += 1.minutes
                    follower.look(id)
                    stored(id).run {
                        state shouldBe RequestState.AVAILABLE
                        grantedAt.shouldBeNull()
                        issue.shouldBeNull()
                    }
                    see(id).run {
                        progress shouldBe RequestProgress.ENDED
                        isActive shouldBe false
                    }
                    refresh(MetadataId("movie"))
                    listOf(request.versionId!!, second.id).forEach { isSought(it) shouldBe false }
                }
            }

            test("a movie whose file somebody replaces by hand is still looked for in its own version") {
                with(fixture) {
                    val (request, second) = grantBoth()
                    val id = request.id!!
                    now += 1.minutes
                    addFileOf(second.id)
                    follower.look(id)
                    // Each time counts by itself.
                    repeat(2) {
                        now += 1.hours
                        val file = MediaLinkDao(db).findByMetadataId(MetadataId("movie"), ContentAccess.All).single()
                        MediaLinkDao(db).deleteById(file.id)
                        refresh(MetadataId("movie"))
                        follower.look(id)
                        isSought(request.versionId!!) shouldBe false
                        now += 40.minutes
                        follower.lookAtAll()
                        addFileOf(second.id)
                        follower.look(id)
                        stored(id).run {
                            state shouldBe RequestState.STARTING
                            grantedAt.shouldNotBeNull()
                        }
                        isSought(request.versionId!!) shouldBe true
                    }
                }
            }

            test("a second version with the same quality isn't waited for") {
                with(fixture) {
                    val movie = addMovie("movie")
                    val first = want(movie, movies())
                    val second = want(movie, movies(), index = 2) { it.copy(isMonitored = false, followsId = first.id) }
                    val id = add(createMediaRequest(LEA, "tmdb:movie:movie").copy(state = RequestState.STARTING, grantedAt = now))
                    starts.start(setOf(id))
                    isSought(first.id) shouldBe true
                    isSought(second.id) shouldBe false
                    now += 1.minutes
                    addFile("movie")
                    follower.look(id)
                    stored(id).state shouldBe RequestState.AVAILABLE
                }
            }

            test("a request stays in its library while its second version loads") {
                with(fixture) {
                    val (request, second) = grantBoth()
                    val other = checkNotNull(library.addDirectory(MediaKind.MOVIE).libraryId)
                    setUp(other)
                    val id = request.id!!
                    load(request.copy(versionId = second.id), listOf("movie"))
                    starts.prepare(setOf(id), other, qualityProfileId = null)
                    stored(id).run {
                        libraryId shouldBe movies()
                        versionId shouldBe request.versionId
                    }
                }
            }

            test("the search for either version of a movie can be stopped") {
                with(fixture) {
                    val (request, second) = grantBoth()
                    val id = request.id!!

                    suspend fun canStop(): Boolean {
                        val isHere = stored(id).state == RequestState.AVAILABLE
                        val filter = if (isHere) RequestFilter.DONE else RequestFilter.ACTIVE
                        return reviews
                            .findAll(filter, requester(LEA), cursor = null)
                            .requests
                            .single()
                            .canStop
                    }
                    canStop() shouldBe false
                    now += 1.minutes
                    addFileOf(request.versionId!!)
                    follower.look(id)
                    stored(id).state shouldBe RequestState.AVAILABLE
                    isSought(second.id) shouldBe true
                    canStop() shouldBe true
                    requests.stop(StopRequestsBody(setOf(id)), requester(LEA)).failures.isEmpty() shouldBe true
                    isSought(second.id) shouldBe false
                    canStop() shouldBe false
                }
            }

            test("a better file for an episode that was here before isn't news") {
                with(fixture) {
                    addShow("show", seasons = mapOf(1 to 2))
                    addFile("show-s1e1", "show", at = now - 9.days)
                    val id = add(
                        createMediaRequest(LEA, "tmdb:tv:show")
                            .copy(mediaKind = MediaKind.TV, season = 1, state = RequestState.STARTING, grantedAt = now),
                    )
                    starts.start(setOf(id))
                    now += 1.minutes
                    load(stored(id), listOf("show-s1e1"), name = "better")
                    follower.look(id)
                    stored(id).run {
                        readyAt.shouldBeNull()
                        state shouldBe RequestState.STARTING
                    }
                    see(id).progress shouldBe RequestProgress.SEARCHING
                }
            }

            test("which episodes are loading") {
                with(fixture) {
                    addShow("show", seasons = mapOf(1 to 4))
                    addFile("show-s1e1", "show")
                    val id = add(
                        createMediaRequest(LEA, "tmdb:tv:show")
                            .copy(mediaKind = MediaKind.TV, season = 1, state = RequestState.STARTING, grantedAt = now),
                    )
                    starts.start(setOf(id))
                    see(id).loading.shouldBeEmpty()
                    load(stored(id), listOf("show-s1e1", "show-s1e2", "show-s1e3"))
                    follower.look(id)
                    see(id).run {
                        progress shouldBe RequestProgress.DOWNLOADING
                        loading shouldBe listOf(LoadingEpisodes(1, listOf(2, 3)))
                    }
                }
            }

            test("an open one that somebody downloads elsewhere") {
                with(fixture) {
                    val movie = addMovie("movie")
                    val version = want(movie, movies())
                    val id = add(createMediaRequest(LEA, "tmdb:movie:movie"))
                    val download = load(stored(id).copy(versionId = version.id), listOf("movie"), AcquisitionState.SENDING)
                    follower.look(id)
                    stored(id).state shouldBe RequestState.OPEN
                    update(download.copy(state = AcquisitionState.DOWNLOADING))
                    follower.look(id)
                    stored(id).run {
                        state shouldBe RequestState.APPROVED
                        news shouldBe RequestNews.APPROVED
                        grantedAt.shouldBeNull()
                    }
                }
            }

            test("an open show that somebody downloads elsewhere still needs an answer as long as episodes are to come") {
                with(fixture) {
                    val show = addShow("show", seasons = mapOf(1 to 3))
                    airsAt("show-s1e3", now + 3.days)
                    val version = want(show, shows())
                    val id = add(createMediaRequest(LEA, "tmdb:tv:show").copy(mediaKind = MediaKind.TV))
                    val download = load(stored(id).copy(versionId = version.id), listOf("show-s1e1", "show-s1e2"))

                    suspend fun checkIsOpen() {
                        follower.look(id)
                        stored(id).run {
                            state shouldBe RequestState.OPEN
                            news.shouldBeNull()
                        }
                    }
                    checkIsOpen()
                    update(download.copy(state = AcquisitionState.FINISHED, importedAt = now))
                    listOf("show-s1e1", "show-s1e2").forEach { addFile(it, "show") }
                    checkIsOpen()
                }
            }

            test("an open show whose last episodes somebody downloads elsewhere is approved") {
                with(fixture) {
                    val show = addShow("show", seasons = mapOf(1 to 2))
                    val version = want(show, shows())
                    val id = add(createMediaRequest(LEA, "tmdb:tv:show").copy(mediaKind = MediaKind.TV))
                    load(stored(id).copy(versionId = version.id), listOf("show-s1e1", "show-s1e2"))
                    follower.look(id)
                    stored(id).run {
                        state shouldBe RequestState.APPROVED
                        grantedAt.shouldBeNull()
                    }
                }
            }

            test("one episode that is downloaded elsewhere decides nothing about all of them") {
                with(fixture) {
                    val show = addShow("show")
                    val version = want(show, shows())
                    val id = add(createMediaRequest(LEA, "tmdb:tv:show").copy(mediaKind = MediaKind.TV))
                    load(stored(id).copy(versionId = version.id), listOf("show-s1e1"))
                    follower.look(id)
                    stored(id).run {
                        state shouldBe RequestState.OPEN
                        news.shouldBeNull()
                    }
                    addFile("show-s1e1", "show")
                    follower.look(id)
                    stored(id).state shouldBe RequestState.OPEN
                }
            }

            test("an older download that is only kept for its site approves nothing") {
                with(fixture) {
                    val request = grantMovie()
                    load(request, listOf("movie"), AcquisitionState.SEEDING) { it.copy(createdAt = now - 20.days) }
                    follower.look(request.id!!)
                    stored(request.id!!).state shouldBe RequestState.STARTING
                }
            }

            test("its version was removed before anything was here") {
                with(fixture) {
                    val request = grantMovie()
                    wanted.delete(MetadataId("movie"))
                    follower.look(request.id!!)
                    stored(request.id!!).run {
                        state shouldBe RequestState.ENDED
                        news shouldBe RequestNews.ENDED
                        grantedAt.shouldBeNull()
                    }
                    see(request.id!!).progress shouldBe RequestProgress.ENDED
                    // It never comes back by itself.
                    lookAtAll()
                    wanted.find(MetadataId("movie"))?.versions.orEmpty() shouldBe emptyList()
                }
            }

            test("the version of an open one was removed, it's only prepared again") {
                with(fixture) {
                    addMovie("movie")
                    val id = add(createMediaRequest(LEA, "tmdb:movie:movie"))
                    starts.prepare(setOf(id)) shouldBe emptyMap()
                    wanted.delete(MetadataId("movie"))
                    follower.look(id)
                    stored(id).run {
                        state shouldBe RequestState.OPEN
                        preparedAt.shouldBeNull()
                    }
                }
            }

            test("a download that a person has cancelled, until somebody tries again") {
                with(fixture) {
                    val request = grantMovie()
                    val id = request.id!!
                    val download = load(request, listOf("movie"))
                    follower.look(id)
                    update(download.copy(state = AcquisitionState.CANCELLED))
                    items.updateAll(request.versionId!!) {
                        it.copy(suggestsBecause = SuggestReason.CANCELLED)
                    }
                    follower.look(id)
                    stored(id).run {
                        state shouldBe RequestState.APPROVED
                        issue shouldBe RequestIssue.DOWNLOAD_CANCELLED
                    }
                    see(id).run {
                        progress shouldBe RequestProgress.PROBLEM
                        canWithdraw shouldBe true
                    }
                }
            }
        }

        context("why it doesn't go on") {
            suspend fun RequestFixture.issueOf(id: Int): RequestIssue? {
                follower.look(id)
                return stored(id).issue
            }

            test("it goes on by itself once that is solved") {
                with(fixture) {
                    val id = grantMovie().id!!
                    hasClient = false
                    issueOf(id) shouldBe RequestIssue.NO_CLIENT
                    hasClient = true
                    hasSite = false
                    issueOf(id) shouldBe RequestIssue.NO_SITES
                    hasSite = true
                    isConnected = false
                    issueOf(id) shouldBe RequestIssue.LIBRARY_DISCONNECTED
                    isConnected = true
                    issueOf(id).shouldBeNull()
                    stored(id).run {
                        state shouldBe RequestState.STARTING
                        grantedAt.shouldNotBeNull()
                    }
                }
            }

            test("what the search has found") {
                with(fixture) {
                    val request = grantMovie()
                    val id = request.id!!
                    now += 1.minutes
                    setSearched(request)
                    issueOf(id) shouldBe RequestIssue.NOTHING_FOUND
                    setSearched(request, WantedSearchResult(seenCount = 4))
                    issueOf(id) shouldBe RequestIssue.NOTHING_SUITABLE
                    setSearched(request, WantedSearchResult(isUnanswered = true))
                    issueOf(id) shouldBe RequestIssue.NO_ANSWER
                    see(id).progress shouldBe RequestProgress.NOT_FOUND_YET
                    stored(id).news.shouldBeNull()
                }
            }

            test("the sites have had enough searches for now") {
                with(fixture) {
                    val request = grantMovie()
                    val id = request.id!!
                    isSiteLimited = true
                    issueOf(id) shouldBe RequestIssue.SITES_LIMITED
                    see(id).progress shouldBe RequestProgress.SEARCHING
                    // What the last search has found says more.
                    now += 1.minutes
                    setSearched(request)
                    issueOf(id) shouldBe RequestIssue.NOTHING_FOUND
                }
            }

            test("a movie that was deleted in another library isn't missing episodes") {
                with(fixture) {
                    addMovie("movie")
                    val id = add(
                        createMediaRequest(LEA, "tmdb:movie:movie").copy(
                            state = RequestState.STARTING,
                            grantedAt = now,
                            needsApproval = false,
                        ),
                    )
                    starts.start(setOf(id))
                    issueOf(id).shouldBeNull()
                    // The server doesn't bring it back by itself.
                    items.updateAll(stored(id).versionId!!) { it.copy(requestGrantedAt = null, nextSearchAt = null) }
                    issueOf(id) shouldBe RequestIssue.WAS_DELETED
                }
            }

            test("a library whose files have no names yet") {
                with(fixture) {
                    db.execute("DELETE FROM library_import")
                    addMovie("movie")
                    val id = add(createMediaRequest(LEA, "tmdb:movie:movie").copy(state = RequestState.STARTING, grantedAt = now))
                    issueOf(id) shouldBe RequestIssue.LIBRARY_NOT_SET_UP
                    see(id).progress shouldBe RequestProgress.PROBLEM
                    setUp()
                    // At most once a minute.
                    issueOf(id) shouldBe RequestIssue.LIBRARY_NOT_SET_UP
                    now += 61.seconds
                    issueOf(id).shouldBeNull()
                    stored(id).versionId.shouldNotBeNull()
                }
            }

            test("a later attempt uses the library that the approver has chosen") {
                with(fixture) {
                    val movie = offerMovie(1)
                    val other = checkNotNull(library.addDirectory(MediaKind.MOVIE).libraryId)
                    setUp(other)
                    val id = add(createMediaRequest(LEA, movie).copy(state = RequestState.STARTING, grantedAt = now, libraryId = other))
                    beforeImport = { throw AcquisitionException(AcquisitionProblem.PROVIDER_UNREACHABLE) }
                    starts.start(setOf(id))
                    stored(id).issue shouldBe RequestIssue.PROVIDER_UNREACHABLE
                    beforeImport = {}
                    now += 11.minutes
                    issueOf(id).shouldBeNull()
                    val title = checkNotNull(stored(id).metadataId)
                    wanted
                        .find(title)
                        ?.versions
                        .orEmpty()
                        .map { it.libraryId } shouldBe listOf(other)
                }
            }

            test("a release that was found but can't be downloaded says why") {
                with(fixture) {
                    val request = grantMovie()
                    val search = ReleaseSearchId("waiting")
                    ReleaseSearchDao(db).save(createReleaseSearch(search, version = wanted.findVersion(request.versionId!!)!!), emptyList())
                    val reasons = mapOf(
                        RefusalReason.NOT_ENOUGH_SPACE to RequestIssue.NO_SPACE,
                        RefusalReason.SPACE_UNKNOWN to RequestIssue.SPACE_UNKNOWN,
                        RefusalReason.UNKNOWN_FILE to RequestIssue.NOTHING_SUITABLE,
                        RefusalReason.LIBRARY_DISCONNECTED to RequestIssue.LIBRARY_DISCONNECTED,
                        null to null,
                    )
                    for ((reason, issue) in reasons) {
                        items.updateAll(request.versionId!!) {
                            it.copy(lastSearchAt = now, lastResult = WantedSearchResult(1, reason), storedSearchId = search)
                        }
                        withClue(reason) { issueOf(request.id!!) shouldBe issue }
                    }
                }
            }

            test("managers are told when it waits because something was deleted") {
                with(fixture) {
                    val request = grantMovie()
                    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                    try {
                        follower.start(scope)
                        asked.emit(request)
                        eventually(5.seconds) { waiting.map { it.id } shouldBe listOf(request.id) }
                    } finally {
                        scope.cancel()
                    }
                }
            }

            test("a user who can't use the library anymore gets nothing more") {
                with(fixture) {
                    val id = grantMovie().id!!
                    limit(LEA, setOf(shows()))
                    issueOf(id) shouldBe RequestIssue.NO_LIBRARY
                    stored(id).activeGrant.shouldBeNull()
                    limit(LEA, maxAge = 6)
                    issueOf(id) shouldBe RequestIssue.NOT_ALLOWED
                    items
                        .findByVersions(listOf(stored(id).versionId!!))
                        .single()
                        .requestGrantedAt
                        .shouldBeNull()
                    now += 1.hours
                    // Its place stays the same until then.
                    issueOf(id) shouldBe RequestIssue.NOT_ALLOWED
                    limit(LEA)
                    issueOf(id).shouldBeNull()
                    stored(id).activeGrant.shouldNotBeNull()
                }
            }

            test("a user whose account is turned off isn't too young") {
                with(fixture) {
                    val id = grantMovie().id!!
                    UserDao(db).updateDisabled(LEA, true, isOidcEnabled = false)
                    issueOf(id) shouldBe RequestIssue.NO_ACCESS
                    stored(id).activeGrant.shouldBeNull()
                    // Trying it again finds the same.
                    now += 1.hours
                    starts.start(setOf(id))
                    stored(id).issue shouldBe RequestIssue.NO_ACCESS
                }
            }

            test("the place that was chosen is kept, also when the server is started again") {
                with(fixture) {
                    val other = checkNotNull(library.addDirectory(MediaKind.MOVIE).libraryId)
                    setUp(other)
                    val id = add(createMediaRequest(LEA, offerMovie(1)))
                    val profile = QualityProfileDao(db).findAll().last().id
                    beforeImport = { throw AcquisitionException(AcquisitionProblem.PROVIDER_UNREACHABLE) }
                    addUser("admin")
                    requests.approve(ApproveRequestsBody(setOf(id), other, profile), requester(UserId("admin"))).failures shouldBe
                        emptyMap()
                    stored(id).run { libraryId to profileId } shouldBe (other to profile)
                    eventually(5.seconds) { stored(id).issue shouldBe RequestIssue.PROVIDER_UNREACHABLE }
                    // It's never put anywhere else when its library is gone.
                    listOf("library_import", "directory").forEach { db.execute("DELETE FROM $it WHERE library_id = ?", other.value) }
                    db.execute("DELETE FROM library WHERE id = ?", other.value)
                    beforeImport = {}
                    now += 11.minutes
                    issueOf(id) shouldBe RequestIssue.NO_LIBRARY
                    stored(id).versionId.shouldBeNull()
                }
            }

            test("the server doesn't look all the time when that fails") {
                with(fixture) {
                    val count = AtomicInteger()
                    val broken = mockk<MediaRequestDao> {
                        coEvery { findActive() } answers {
                            count.incrementAndGet()
                            throw IllegalStateException("broken")
                        }
                        coEvery { deleteWithdrawn(any()) } answers { throw IllegalStateException("broken") }
                    }
                    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                    try {
                        createFollower(broken).start(scope, fullInterval = 200.milliseconds)
                        delay(1.seconds)
                        count.get() shouldBeInRange 2..6
                    } finally {
                        scope.cancel()
                    }
                }
            }
        }

        context("after a restart") {
            test("a title that takes long to import doesn't hold up the others") {
                with(fixture) {
                    val movie = grantMovie().id!!
                    val slow = add(createMediaRequest(LEA, offerMovie(1)).copy(state = RequestState.STARTING, grantedAt = now))
                    val imported = CompletableDeferred<Unit>()
                    beforeImport = { imported.await() }
                    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                    try {
                        follower.start(scope)
                        eventually(5.seconds) { locks.tryWithLock(slow) { } shouldBe false }
                        now += 1.minutes
                        addFile("movie")
                        refresh(MetadataId("movie"))
                        eventually(5.seconds) { stored(movie).state shouldBe RequestState.AVAILABLE }
                        imported.complete(Unit)
                        eventually(5.seconds) { stored(slow).activeGrant.shouldNotBeNull() }
                    } finally {
                        imported.complete(Unit)
                        scope.cancel()
                    }
                }
            }

            test("a request that was granted, but not prepared") {
                with(fixture) {
                    offerMovie(1)
                    val id = add(createMediaRequest(LEA, "tmdb:movie:1").copy(state = RequestState.STARTING, grantedAt = now))
                    lookAtAll()
                    stored(id).run {
                        versionId.shouldNotBeNull()
                        appliedAt shouldBe grantedAt
                        state shouldBe RequestState.STARTING
                    }
                    lookAtAll()
                    coVerify(exactly = 1) { downloads.grant(id) }
                }
            }

            test("a slow import isn't taken for a title that was removed") {
                with(fixture) {
                    offerMovie(1)
                    val id = add(createMediaRequest(LEA, "tmdb:movie:1").copy(state = RequestState.STARTING, grantedAt = now))
                    var state: RequestState? = null
                    beforeImport = { state = stored(id).state }
                    follower.look(id)
                    state shouldBe RequestState.STARTING
                    stored(id).state shouldBe RequestState.STARTING
                }
            }

            test("withdrawn ones are kept for a while, as they count for the day") {
                with(fixture) {
                    val id = ask(LEA, offerMovie(1)).request.id
                    requests.withdraw(id, LEA)
                    dao.deleteWithdrawn(now - 30.days)
                    stored(id).state shouldBe RequestState.WITHDRAWN
                    dao.deleteWithdrawn(now + 1.days)
                    dao.find(id).shouldBeNull()
                }
            }
        }
    })
