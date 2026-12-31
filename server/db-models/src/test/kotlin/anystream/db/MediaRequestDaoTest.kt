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
package anystream.db

import anystream.db.tables.references.ACQUISITION
import anystream.db.tables.references.DELETED_TITLE
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MEDIA_LINK_RELEASE
import anystream.db.tables.references.MEDIA_REQUEST
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.SHOW_ORDER
import anystream.db.tables.references.USER
import anystream.db.tables.references.WANTED_VERSION
import anystream.db.util.awaitFirstOrNull
import anystream.models.AcquisitionId
import anystream.models.AcquisitionReplacedFileRow
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionState
import anystream.models.AuthSource
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.GrantedItemChange
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MediaLinkReleaseRow
import anystream.models.MediaRequestRow
import anystream.models.MetadataId
import anystream.models.MonitoredSeasonRow
import anystream.models.QualityProfileId
import anystream.models.ReleaseOrigin
import anystream.models.ReleaseSearchId
import anystream.models.RequestFilter
import anystream.models.RequestIssue
import anystream.models.RequestNews
import anystream.models.RequestProblem
import anystream.models.RequestState
import anystream.models.SuggestReason
import anystream.models.UserId
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedVersionRow
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import org.jooq.DSLContext
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val NOW = ACQUISITION_TIME + 1.hours
private val USER_1 = UserId("user1")
private val USER_2 = UserId("user2")
private val ADMIN = UserId("admin")
private const val SHOW = "tmdb:tv:1"

/** Two users, somebody who approves, and what they ask for. */
private class Requests(
    val db: DSLContext,
) {
    val library = TestLibrary(db)
    val titles = WantedTitleDao(db)
    val items = WantedItemDao(db)
    val acquisitions = AcquisitionDao(db)
    val searches = ReleaseSearchDao(db)
    val dao = MediaRequestDao(db)

    suspend fun addUsers() {
        listOf(USER_1, USER_2, ADMIN).forEach { library.addUser(it.value) }
    }

    suspend fun add(request: MediaRequestRow): MediaRequestRow =
        dao.create(request, dailyLimit = null).shouldBeInstanceOf<CreateRequestResult.Created>().request

    suspend fun addMovie(isMonitored: Boolean = false): WantedVersionRow {
        val movie = library.addMovie("movie", hasFile = false)
        val version = createWantedVersion(movie, library.libraryId(MediaKind.MOVIE)).copy(isMonitored = isMonitored)
        titles.add(createWantedTitle(movie), version)
        items.add(listOf(createWantedItem(version)))
        return version
    }

    /** Like a copy in 4K that was added together with the [first] one. */
    suspend fun addSecond(first: WantedVersionRow): WantedVersionRow {
        val version = createWantedVersion(first.metadataId, first.libraryId, 2)
            .copy(isMonitored = false, followsId = first.id, qualityProfileId = QualityProfileId("000000000000000000000002"))
        titles.addVersion(createWantedTitle(first.metadataId), version)
        items.add(items.findByVersions(listOf(first.id)).map { it.copy(versionId = version.id) })
        return version
    }

    /** Its first file is here. */
    suspend fun setReady(
        request: MediaRequestRow,
        version: WantedVersionRow,
    ): MediaRequestRow {
        change(version, version.metadataId.value) { it.copy(fileState = WantedFileState.COMPLETE) }
        return dao
            .move(listOf(request.id!!), setOf(RequestState.OPEN, RequestState.STARTING, RequestState.APPROVED), NOW + 1.minutes) {
                it.copy(state = RequestState.AVAILABLE, readyAt = NOW + 1.minutes)
            }.single()
    }

    /** With two episodes in each of the seasons 0 to 2, `show-s1e2` is the second one of the first. */
    suspend fun addShow(isMonitored: Boolean = false): WantedVersionRow {
        val show = library.addShow("show", mapOf(0 to 2, 1 to 2, 2 to 2), hasFile = { _, _ -> false }, airedAt = NOW - 9.days)
        val version = createWantedVersion(show, library.libraryId(MediaKind.TV)).copy(isMonitored = isMonitored)
        titles.add(createWantedTitle(show), version)
        items.add(titles.findEpisodes(listOf(show)).map { createEpisodeItem(version, it.id).copy(isMonitored = isMonitored) })
        return version
    }

    suspend fun change(
        version: WantedVersionRow,
        vararg ids: String,
        change: (WantedItemRow) -> WantedItemRow,
    ) = ids.forEach { items.update(version.id, MetadataId(it), change).shouldNotBeNull() }

    suspend fun item(
        version: WantedVersionRow,
        id: String,
    ): WantedItemRow = items.find(version.id, MetadataId(id)).shouldNotBeNull()

    suspend fun findGranted(version: WantedVersionRow): List<String> =
        items
            .findByVersions(listOf(version.id))
            .filter { it.requestGrantedAt != null }
            .map { it.metadataId.value }
            .sorted()

    /** Approved for the [version] at [at], as the server does it. */
    suspend fun approve(
        request: MediaRequestRow,
        version: WantedVersionRow,
        at: Instant = NOW,
        deleted: Set<MetadataId> = emptySet(),
    ): GrantedItems {
        val id = request.id!!
        dao.move(listOf(id), setOf(RequestState.OPEN), at) {
            it.copy(state = RequestState.STARTING, grantedAt = at, decidedBy = ADMIN, decidedAt = at)
        }
        dao.prepare(listOf(id), version.id, at)
        return dao.grant(id, at, deleted, at).shouldNotBeNull()
    }

    suspend fun find(request: MediaRequestRow): MediaRequestRow = dao.find(request.id!!).shouldNotBeNull()

    suspend fun addDownload(
        version: WantedVersionRow,
        vararg ids: String,
        id: String = "download",
        state: AcquisitionState = AcquisitionState.DOWNLOADING,
        change: (AcquisitionRow) -> AcquisitionRow = { it },
    ): AcquisitionRow {
        val row = createAcquisition(id, version.metadataId, version.libraryId, state, infoHash = id).copy(versionId = version.id)
        acquisitions.insert(change(row), ids.map(::MetadataId))
        return acquisitions.find(row.id).shouldNotBeNull()
    }

    suspend fun setState(
        download: AcquisitionRow,
        state: AcquisitionState,
    ) {
        db
            .update(ACQUISITION)
            .set(ACQUISITION.STATE, state)
            .where(ACQUISITION.ID.eq(download.id))
            .awaitFirstOrNull()
    }

    suspend fun end(
        request: MediaRequestRow,
        to: RequestState,
        answer: String? = null,
        at: Instant = NOW + 1.hours,
    ): EndedRequests = dao.end(listOf(request.id!!), to, find(request).metadataId, ADMIN, at, answer)
}

private suspend fun DSLContext.addDeleted(id: String) {
    insertInto(DELETED_TITLE).set(DELETED_TITLE.METADATA_ID, MetadataId(id)).set(DELETED_TITLE.DELETED_AT, NOW).awaitFirstOrNull()
}

private fun forShow(
    season: Int? = null,
    user: UserId = USER_1,
) = createMediaRequest(user, SHOW).copy(mediaKind = MediaKind.TV, season = season)

class MediaRequestDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val requests by bindForTest({ Requests(db) })
        beforeTest { requests.addUsers() }

        context("asking") {
            test("everything about a request is stored") {
                with(requests) {
                    val request = forShow(2).copy(
                        title = "Show",
                        year = 2024,
                        posterUrl = "https://images.test/show.jpg",
                        minAge = 12,
                        episodeOrder = "dvd",
                        issue = RequestIssue.NOTHING_FOUND,
                        changedItems = listOf(
                            GrantedItemChange(MetadataId("episode"), wasGone = true, suggestedBecause = SuggestReason.EXISTING),
                        ),
                    )
                    val stored = add(request)
                    stored shouldBe request.copy(id = stored.id)
                    dao.find(stored.id!!) shouldBe stored
                    stored.isUnseen shouldBe false
                    dao.find(99).shouldBeNull()
                }
            }

            test("nobody has two requests for the same") {
                with(requests) {
                    val first = add(forShow(1))
                    dao.create(forShow(1), null).shouldBeInstanceOf<CreateRequestResult.Present>().request shouldBe first
                    add(forShow(2))
                    val all = add(forShow())
                    dao.create(forShow(), null).shouldBeInstanceOf<CreateRequestResult.Present>().request shouldBe all
                    // All episodes include the season.
                    dao.create(forShow(3), null).shouldBeInstanceOf<CreateRequestResult.Present>().request shouldBe all
                    // Their own one says more about it.
                    dao.create(forShow(1), null).shouldBeInstanceOf<CreateRequestResult.Present>().request shouldBe first
                    add(forShow(1, USER_2))
                }
            }

            test("one that is over doesn't count, except when more of it still comes") {
                with(requests) {
                    listOf(RequestState.DENIED, RequestState.WITHDRAWN, RequestState.ENDED, RequestState.AVAILABLE).forEach {
                        add(forShow(1).copy(state = it))
                    }
                    val granted = add(forShow(1).copy(state = RequestState.AVAILABLE, grantedAt = NOW))
                    dao.create(forShow(1), null).shouldBeInstanceOf<CreateRequestResult.Present>().request shouldBe granted
                    // That one doesn't include the others.
                    add(forShow())
                }
            }

            test("a user can only ask for so much in a day, also when they withdraw it") {
                with(requests) {
                    add(createMediaRequest(USER_1, "old").copy(createdAt = NOW - 25.hours))
                    add(createMediaRequest(USER_1, "withdrawn").copy(state = RequestState.WITHDRAWN, createdAt = NOW - 23.hours))
                    add(createMediaRequest(USER_2, "other").copy(createdAt = NOW))
                    val request = createMediaRequest(USER_1, "new").copy(createdAt = NOW)
                    dao.create(request, dailyLimit = 1) shouldBe CreateRequestResult.TooMany
                    val created = dao.create(request, dailyLimit = 2).shouldBeInstanceOf<CreateRequestResult.Created>()
                    dao.create(createMediaRequest(USER_1, "newer").copy(createdAt = NOW), dailyLimit = 2) shouldBe
                        CreateRequestResult.TooMany
                    // It isn't a new one.
                    dao.create(request, dailyLimit = 2).shouldBeInstanceOf<CreateRequestResult.Present>().request shouldBe created.request
                }
            }

            test("all profiles of an account share its limit, also those that are gone") {
                with(requests) {
                    suspend fun addProfile(name: String) =
                        UserDao(db)
                            .insertUser(
                                createUserObject().copy(
                                    id = UserId(name),
                                    username = name,
                                    authSource = AuthSource.MANAGED,
                                    householdId = USER_1,
                                ),
                                emptySet(),
                            ).id
                    val child = addProfile("child")

                    suspend fun ask(
                        user: UserId,
                        id: String,
                    ) = dao.create(createMediaRequest(user, id).copy(createdAt = NOW), dailyLimit = 3)
                    ask(USER_1, "1").shouldBeInstanceOf<CreateRequestResult.Created>()
                    ask(child, "2").shouldBeInstanceOf<CreateRequestResult.Created>()
                    ask(child, "3").shouldBeInstanceOf<CreateRequestResult.Created>()
                    listOf(USER_1, child).forEach { ask(it, "4") shouldBe CreateRequestResult.TooMany }
                    ask(USER_2, "4").shouldBeInstanceOf<CreateRequestResult.Created>()

                    UserDao(db).deleteUser(child) shouldBe DeleteUserResult.DELETED
                    ask(addProfile("new child"), "4") shouldBe CreateRequestResult.TooMany
                }
            }
        }

        context("lists") {
            test("users find their own requests, the newest first and in pages") {
                with(requests) {
                    val all = (1..5).map { add(createMediaRequest(USER_1, "$it")) }
                    add(createMediaRequest(USER_2, "1"))
                    dao.end(listOf(all[1].id!!), RequestState.WITHDRAWN, null, USER_1, NOW)
                    val first = dao.findOwn(USER_1, ContentAccess.All, limit = 2)
                    first.map { it.remoteId } shouldBe listOf("5", "4")
                    dao.findOwn(USER_1, ContentAccess.All, limit = 5, before = first.last().id).map { it.remoteId } shouldBe
                        listOf("3", "1")
                }
            }

            test("all news of a user can be found, however old the request is") {
                with(requests) {
                    val old = add(createMediaRequest(USER_1, "old"))
                    (1..3).forEach { add(createMediaRequest(USER_1, "$it")) }
                    dao.end(listOf(old.id!!), RequestState.DENIED, null, ADMIN, NOW)

                    suspend fun findUnseen() = dao.findOwn(USER_1, ContentAccess.All, limit = 2, isUnseen = true).map { it.remoteId }
                    findUnseen() shouldBe listOf("old")
                    dao.setSeen(USER_1, listOf(old.id!!), NOW)
                    findUnseen().shouldBeEmpty()
                }
            }

            test("a title is only known to those who have asked for it themselves") {
                with(requests) {
                    val version = addMovie()
                    val ids = listOf(version.metadataId)
                    MetadataDao(db).findOnlyWanted(ids) shouldBe ids.toSet()
                    val request = add(createMediaRequest(USER_1))
                    dao.prepare(listOf(request.id!!), version.id, NOW)
                    dao.findTitlesOf(USER_1, ids) shouldBe ids.toSet()
                    dao.findTitlesOf(USER_2, ids).shouldBeEmpty()
                }
            }

            test("titles for older people are left out, by the rating that the server has now") {
                with(requests) {
                    library.addMovie("adult", hasFile = false, minAge = 18)
                    library.addMovie("child", hasFile = false, minAge = 6)
                    library.addMovie("unrated", hasFile = false)
                    add(createMediaRequest(USER_1, "stored 18").copy(minAge = 18))
                    add(createMediaRequest(USER_1, "stored 12").copy(minAge = 12))
                    add(createMediaRequest(USER_1, "unknown"))
                    add(createMediaRequest(USER_1, "now 18").copy(minAge = 6, metadataId = MetadataId("adult")))
                    add(createMediaRequest(USER_1, "now 6").copy(minAge = 18, metadataId = MetadataId("child")))
                    add(createMediaRequest(USER_1, "still 18").copy(minAge = 18, metadataId = MetadataId("unrated")))

                    suspend fun find(access: ContentAccess): Set<String> {
                        val own = dao.findOwn(USER_1, access, limit = 9).map { it.remoteId }.toSet()
                        dao.findAll(RequestFilter.OPEN, access, limit = 9).map { it.remoteId }.toSet() shouldBe own
                        dao.countToReview(access) shouldBe own.size
                        return own
                    }
                    find(ContentAccess(maxAge = 12)) shouldBe setOf("stored 12", "now 6")
                    find(ContentAccess(maxAge = 12, allowsUnrated = true)) shouldBe setOf("stored 12", "now 6", "unknown")
                    find(ContentAccess.All) shouldHaveSize 6
                }
            }

            test("the check of an age is the same for a stored rating and for the titles of the library") {
                with(requests) {
                    val ratings = listOf(null, 0, 12, 18)
                    ratings.forEach { library.addMovie("rated $it", minAge = it) }
                    val limits = listOf(null, 0, 11, 12, 18, 21)
                    val accesses = limits.flatMap { listOf(ContentAccess(maxAge = it), ContentAccess(maxAge = it, allowsUnrated = true)) }
                    accesses.forEach { access ->
                        val visible = db
                            .select(METADATA.TITLE)
                            .from(METADATA)
                            .where(access.allowsTitle())
                            .fetch()
                            .map { it.value1() }
                            .toSet()
                        withClue(access) { ratings.filter(access::allowsAge).map { "rated $it" }.toSet() shouldBe visible }
                    }
                }
            }

            test("each request is in one list of those who approve") {
                with(requests) {
                    fun add(
                        name: String,
                        state: RequestState,
                        issue: RequestIssue? = null,
                        isGranted: Boolean = false,
                    ) = createMediaRequest(USER_1, name).copy(state = state, issue = issue, grantedAt = NOW.takeIf { isGranted })
                    listOf(
                        add("open 1", RequestState.OPEN),
                        add("open 2", RequestState.OPEN),
                        add("starting", RequestState.STARTING, RequestIssue.NO_SPACE, isGranted = true),
                        add("approved", RequestState.APPROVED, RequestIssue.NOTHING_FOUND),
                        add("later", RequestState.AVAILABLE, RequestIssue.NOT_RELEASED, isGranted = true),
                        add("fine", RequestState.AVAILABLE, isGranted = true),
                        add("stuck", RequestState.AVAILABLE, RequestIssue.DOWNLOAD_FAILED, isGranted = true),
                        add("stopped", RequestState.AVAILABLE, RequestIssue.INCOMPLETE),
                        add("denied", RequestState.DENIED),
                        add("withdrawn", RequestState.WITHDRAWN),
                        add("ended", RequestState.ENDED),
                    ).forEach { add(it) }

                    suspend fun find(filter: RequestFilter) = dao.findAll(filter, ContentAccess.All, limit = 99).map { it.remoteId }
                    find(RequestFilter.OPEN) shouldBe listOf("open 1", "open 2")
                    find(RequestFilter.ACTIVE) shouldBe listOf("stuck", "approved", "starting")
                    find(RequestFilter.DONE) shouldBe listOf("ended", "withdrawn", "denied", "stopped", "fine", "later")
                    val page = dao.findAll(RequestFilter.DONE, ContentAccess.All, limit = 2)
                    dao.findAll(RequestFilter.DONE, ContentAccess.All, limit = 2, before = page.last().id).map { it.remoteId } shouldBe
                        listOf("denied", "stopped")
                    // The open ones, no space and the failed one.
                    dao.countToReview(ContentAccess.All) shouldBe 4
                }
            }

            test("what several users ask for counts once") {
                with(requests) {
                    listOf(USER_1, USER_2).forEach { user ->
                        add(createMediaRequest(user))
                        add(forShow(1, user))
                    }
                    add(forShow(2))
                    add(forShow())
                    dao.countToReview(ContentAccess.All) shouldBe 4
                }
            }

            test("something can still happen to a request that waits, has a grant or isn't ready") {
                with(requests) {
                    val movie = library.addMovie("movie")
                    val states = RequestState.entries.map { add(createMediaRequest(USER_1, "$it").copy(state = it, metadataId = movie)) }
                    add(createMediaRequest(USER_1, "ready").copy(state = RequestState.AVAILABLE, readyAt = NOW))
                    val granted = add(
                        createMediaRequest(USER_1, "more").copy(state = RequestState.AVAILABLE, readyAt = NOW, grantedAt = NOW),
                    )
                    val active = states.filter { !it.state.isFinal }
                    dao.findActive() shouldBe active + granted
                    dao.findActive(listOf(movie)) shouldBe active
                    dao.findActive(emptyList()).shouldBeEmpty()
                    dao.findByTitle("OPEN").map { it.state } shouldBe listOf(RequestState.OPEN)
                    dao.findByTitle("other", movie) shouldBe states.reversed()
                }
            }
        }

        context("states") {
            test("a request only moves from an expected state") {
                with(requests) {
                    val request = add(createMediaRequest(USER_1))
                    val moved = dao.move(listOf(request.id!!, 99), setOf(RequestState.OPEN), NOW) {
                        it.copy(state = RequestState.STARTING, grantedAt = NOW, decidedBy = ADMIN, decidedAt = NOW, chosenAt = NOW)
                    }
                    moved.single() shouldBe
                        request.copy(state = RequestState.STARTING, grantedAt = NOW, decidedBy = ADMIN, decidedAt = NOW, chosenAt = NOW)
                    dao.move(listOf(request.id!!), setOf(RequestState.OPEN), NOW) { error("It isn't open anymore") }.shouldBeEmpty()
                    find(request) shouldBe moved.single()
                }
            }

            test("impossible steps change nothing") {
                with(requests) {
                    val possible = mapOf(
                        RequestState.OPEN to setOf(RequestState.STARTING, RequestState.APPROVED, RequestState.AVAILABLE),
                        RequestState.STARTING to
                            setOf(RequestState.OPEN, RequestState.APPROVED, RequestState.AVAILABLE, RequestState.ENDED),
                        RequestState.APPROVED to setOf(RequestState.AVAILABLE, RequestState.ENDED),
                        RequestState.AVAILABLE to emptySet(),
                    )
                    RequestState.entries.forEach { from ->
                        RequestState.entries.filter { it != from }.forEach { to ->
                            val request = add(createMediaRequest(USER_1, "$from $to").copy(state = from))

                            suspend fun move() = dao.move(listOf(request.id!!), RequestState.entries.toSet(), NOW) { it.copy(state = to) }
                            withClue("$from to $to") {
                                when {
                                    from.isFinal -> {
                                        move().shouldBeEmpty()
                                        find(request) shouldBe request
                                    }

                                    to in possible.getValue(from) -> {
                                        move().single().state shouldBe to
                                    }

                                    else -> {
                                        shouldThrow<IllegalStateException> { move() }
                                        find(request) shouldBe request
                                    }
                                }
                            }
                        }
                    }
                }
            }

            test("a change can't touch what was asked for, and an open request has no grant") {
                with(requests) {
                    val request = add(forShow(1))
                    dao
                        .move(listOf(request.id!!), setOf(RequestState.OPEN), NOW) {
                            forShow(2, USER_2).copy(id = 99, createdAt = NOW, preparedAt = NOW, news = RequestNews.ENDED)
                        }.single() shouldBe request.copy(preparedAt = NOW)
                    shouldThrow<IllegalStateException> {
                        dao.move(listOf(request.id!!), setOf(RequestState.OPEN), NOW) { it.copy(grantedAt = NOW) }
                    }
                }
            }

            test("the user is told what they wait for, and each thing once") {
                with(requests) {
                    val request = add(createMediaRequest(USER_1))
                    val id = listOf(request.id!!)
                    val any = RequestState.entries.toSet()

                    suspend fun move(
                        at: Instant,
                        change: (MediaRequestRow) -> MediaRequestRow,
                    ) = dao.move(id, any, at, change).single().let { it.news to it.newsAt }
                    move(NOW) { it.copy(state = RequestState.STARTING, grantedAt = NOW) } shouldBe (null to null)
                    val approvedAt = NOW + 1.minutes
                    move(approvedAt) { it.copy(state = RequestState.APPROVED) } shouldBe (RequestNews.APPROVED to approvedAt)
                    move(NOW + 2.minutes) { it.copy(issue = RequestIssue.NO_SPACE) } shouldBe (RequestNews.APPROVED to approvedAt)
                    find(request).isUnseen shouldBe true
                    dao.setSeen(USER_1, id, approvedAt)
                    find(request).isUnseen shouldBe false
                    // Something else happens in the same moment.
                    val ready = RequestNews.READY to approvedAt + 1.milliseconds
                    move(approvedAt) { it.copy(readyAt = approvedAt) } shouldBe ready
                    find(request).isUnseen shouldBe true
                    move(NOW + 4.minutes) { it.copy(state = RequestState.AVAILABLE, readyAt = NOW + 4.minutes) } shouldBe ready
                    find(request).readyAt shouldBe approvedAt
                }
            }

            test("nobody is told that something was approved which nobody had to approve") {
                with(requests) {
                    val request =
                        add(createMediaRequest(USER_1).copy(state = RequestState.STARTING, needsApproval = false, grantedAt = NOW))
                    val states = setOf(RequestState.STARTING, RequestState.APPROVED)
                    dao
                        .move(listOf(request.id!!), states, NOW) { it.copy(state = RequestState.APPROVED) }
                        .single()
                        .news
                        .shouldBeNull()
                    dao.move(listOf(request.id!!), states, NOW) { it.copy(state = RequestState.ENDED) }.single().run {
                        news shouldBe RequestNews.ENDED
                        grantedAt.shouldBeNull()
                    }
                }
            }

            test("only the own news up to a time are seen") {
                with(requests) {
                    // The time as text would be the wrong way round for these.
                    val newsAt = NOW + 500.milliseconds
                    val request = add(createMediaRequest(USER_1).copy(news = RequestNews.READY, newsAt = newsAt))
                    val other = add(createMediaRequest(USER_2).copy(news = RequestNews.READY, newsAt = NOW))
                    val ids = listOf(request.id!!, other.id!!, 99)
                    dao.setSeen(USER_1, ids, NOW)
                    find(request) shouldBe request
                    dao.setSeen(USER_1, ids, newsAt)
                    find(request).run {
                        seenAt shouldBe newsAt
                        isUnseen shouldBe false
                    }
                    find(other) shouldBe other
                }
            }
        }

        context("grants") {
            test("a movie without a file is downloaded, and its earlier failures don't count") {
                with(requests) {
                    val version = addMovie()
                    val request = add(createMediaRequest(USER_1))
                    approve(request, version).run {
                        granted shouldContainExactly setOf(version.metadataId)
                        gone.shouldBeEmpty()
                    }
                    item(version, "movie") shouldBe createWantedItem(version).copy(requestGrantedAt = NOW, attemptsResetAt = NOW)
                    find(request).run {
                        metadataId shouldBe version.metadataId
                        versionId shouldBe version.id
                        preparedAt shouldBe NOW
                        activeGrant shouldBe NOW
                        changedItems shouldBe emptyList()
                    }
                    dao.findGrants(listOf(version.id, version.id)) shouldBe mapOf(version.id to listOf(find(request)))
                    // The version stays as it was.
                    titles.findVersion(version.id) shouldBe version
                }
            }

            test("only episodes of the request that have no file") {
                with(requests) {
                    val version = addShow()
                    change(version, "show-s1e1") { it.copy(fileState = WantedFileState.BELOW_TARGET) }
                    val one = add(forShow(1))
                    approve(one, version).granted.map { it.value } shouldBe listOf("show-s1e2")
                    findGranted(version) shouldBe listOf("show-s1e2")
                    approve(add(forShow(user = USER_2)), version, NOW + 1.minutes)
                    findGranted(version) shouldBe listOf("show-s1e2", "show-s2e1", "show-s2e2")
                    item(version, "show-s1e2").requestGrantedAt shouldBe NOW + 1.minutes
                    item(version, "show-s1e1") shouldBe
                        createEpisodeItem(version, MetadataId("show-s1e1"))
                            .copy(isMonitored = false, fileState = WantedFileState.BELOW_TARGET)
                    listOf("show-s0e1", "show-s0e2").forEach { item(version, it).attemptsResetAt.shouldBeNull() }
                }
            }

            test("files are never touched, whatever is known about them") {
                with(requests) {
                    val version = addMovie()
                    val states = WantedFileState.entries - WantedFileState.NONE - WantedFileState.GONE
                    states.forEachIndexed { index, state ->
                        change(version, "movie") { it.copy(fileState = state, keepsFile = true, suggestsBecause = SuggestReason.EXISTING) }
                        val before = item(version, "movie")
                        approve(add(createMediaRequest(USER_1, "$index")), version).granted.shouldBeEmpty()
                        item(version, "movie") shouldBe before
                    }
                }
            }

            test("deleted episodes come back when a person says yes") {
                with(requests) {
                    val version = addShow()
                    change(version, "show-s1e1") { it.copy(fileState = WantedFileState.GONE, keepsFile = true) }
                    db.addDeleted("show-s1e2")
                    approve(add(forShow(1)), version).run {
                        granted.map { it.value }.toSet() shouldBe setOf("show-s1e1", "show-s1e2")
                        gone.shouldBeEmpty()
                        request.state shouldBe RequestState.STARTING
                    }
                    item(version, "show-s1e1").run {
                        fileState shouldBe WantedFileState.NONE
                        keepsFile shouldBe false
                        releasesResetAt shouldBe NOW
                    }
                    item(version, "show-s1e2").releasesResetAt.shouldBeNull()
                }
            }

            listOf<Pair<String, suspend Requests.(WantedVersionRow) -> Set<MetadataId>>>(
                "that an item remembers" to { version ->
                    change(version, "show-s1e1") { it.copy(fileState = WantedFileState.GONE, keepsFile = true) }
                    emptySet()
                },
                "that was never monitored" to {
                    db.addDeleted("show-s1e1")
                    emptySet()
                },
                "that is missing on its disk" to { setOf(MetadataId("show-s1e1")) },
            ).forEach { (what, delete) ->
                test("the server asks a person before it brings back anything $what") {
                    with(requests) {
                        val version = addShow()
                        val deleted = delete(version)
                        val before = items.findByVersions(listOf(version.id))
                        val automatic = forShow().copy(state = RequestState.STARTING, needsApproval = false, grantedAt = NOW)
                        val request = add(automatic)
                        dao.prepare(listOf(request.id!!), version.id, NOW)
                        dao.grant(request.id!!, NOW, deleted, NOW).shouldNotBeNull().run {
                            granted.shouldBeEmpty()
                            gone.map { it.value } shouldBe listOf("show-s1e1")
                            this.request shouldBe find(request)
                        }
                        find(request).run {
                            state shouldBe RequestState.OPEN
                            issue shouldBe RequestIssue.WAS_DELETED
                            needsApproval shouldBe true
                            grantedAt.shouldBeNull()
                            news.shouldBeNull()
                        }
                        items.findByVersions(listOf(version.id)) shouldBe before
                        dao.countToReview(ContentAccess.All) shouldBe 1
                        dao.grant(request.id!!, NOW, deleted, NOW).shouldBeNull()

                        // The other season has nothing that was deleted.
                        val other = add(automatic.copy(userId = USER_2, season = 2))
                        dao.prepare(listOf(other.id!!), version.id, NOW)
                        dao.grant(other.id!!, NOW, deleted, NOW).shouldNotBeNull().run {
                            granted.map { it.value }.toSet() shouldBe setOf("show-s2e1", "show-s2e2")
                            gone.shouldBeEmpty()
                        }

                        approve(request, version, NOW + 1.hours, deleted).granted shouldHaveSize 4
                        find(request).state shouldBe RequestState.STARTING
                    }
                }
            }

            test("one deleted episode doesn't stop what the server downloads already") {
                with(requests) {
                    val version = addShow()
                    val request = add(forShow(1).copy(state = RequestState.STARTING, needsApproval = false, grantedAt = NOW))
                    val id = listOf(request.id!!)
                    dao.prepare(id, version.id, NOW)
                    dao.grant(request.id!!, NOW, emptySet(), NOW).shouldNotBeNull().granted shouldHaveSize 2
                    dao.move(id, setOf(RequestState.STARTING), NOW) { it.copy(state = RequestState.APPROVED) }
                    db.addDeleted("show-s1e1")
                    val later = NOW + 1.hours
                    dao.move(id, setOf(RequestState.APPROVED), later) { it.copy(grantedAt = later) }
                    dao.grant(request.id!!, later, emptySet(), later).shouldNotBeNull().run {
                        granted.map { it.value } shouldBe listOf("show-s1e2")
                        gone.map { it.value } shouldBe listOf("show-s1e1")
                    }
                    findGranted(version) shouldBe listOf("show-s1e2")
                    dao.askAboutDeleted(id, later).shouldBeEmpty()
                    find(request).state shouldBe RequestState.APPROVED
                }
            }

            test("something that is deleted while the server looks for it needs a person") {
                with(requests) {
                    val version = addMovie()
                    val request =
                        add(createMediaRequest(USER_1).copy(state = RequestState.STARTING, needsApproval = false, grantedAt = NOW))
                    val byPerson = add(createMediaRequest(USER_2))
                    dao.prepare(listOf(request.id!!), version.id, NOW)
                    dao.grant(request.id!!, NOW, emptySet(), NOW).shouldNotBeNull().granted shouldHaveSize 1
                    approve(byPerson, version)
                    dao.askAboutDeleted(listOf(request.id!!, byPerson.id!!), NOW).map { it.id } shouldBe listOf(request.id)
                    find(request).run {
                        state shouldBe RequestState.OPEN
                        issue shouldBe RequestIssue.WAS_DELETED
                    }
                    find(byPerson).state shouldBe RequestState.STARTING
                    findGranted(version) shouldBe listOf("movie")
                }
            }

            test("a grant is applied once, so that what happens afterwards counts") {
                with(requests) {
                    val version = addMovie()
                    change(version, "movie") { it.copy(suggestsBecause = SuggestReason.EXISTING) }
                    val request = add(createMediaRequest(USER_1))
                    approve(request, version)
                    change(version, "movie") { it.copy(suggestsBecause = SuggestReason.CANCELLED) }
                    dao.grant(request.id!!, NOW, emptySet(), NOW + 1.minutes).shouldNotBeNull().granted shouldHaveSize 1
                    item(version, "movie").run {
                        suggestsBecause shouldBe SuggestReason.CANCELLED
                        attemptsResetAt shouldBe NOW
                    }
                    // Its file was deleted since.
                    change(version, "movie") { it.copy(fileState = WantedFileState.GONE, requestGrantedAt = null) }
                    dao.grant(request.id!!, NOW, emptySet(), NOW + 2.minutes).shouldNotBeNull().run {
                        granted.shouldBeEmpty()
                        gone shouldHaveSize 1
                    }
                    item(version, "movie").fileState shouldBe WantedFileState.GONE
                }
            }

            test("nothing is granted that was denied or changed meanwhile") {
                with(requests) {
                    val version = addMovie()
                    val before = item(version, "movie")
                    val request = add(createMediaRequest(USER_1))
                    val id = request.id!!
                    dao.grant(id, NOW, emptySet(), NOW).shouldBeNull()
                    dao.move(listOf(id), setOf(RequestState.OPEN), NOW) { it.copy(state = RequestState.STARTING, grantedAt = NOW) }
                    // It has no version yet.
                    dao.grant(id, NOW, emptySet(), NOW).shouldBeNull()
                    dao.prepare(listOf(id), version.id, NOW)
                    dao.grant(id, NOW - 1.seconds, emptySet(), NOW).shouldBeNull()
                    end(request, RequestState.DENIED)
                    dao.grant(id, NOW, emptySet(), NOW).shouldBeNull()
                    dao.prepare(listOf(id), version.id, NOW).shouldBeEmpty()
                    dao.grant(99, NOW, emptySet(), NOW).shouldBeNull()
                    item(version, "movie") shouldBe before
                }
            }

            test("a season in another order isn't downloaded") {
                with(requests) {
                    val version = addShow()
                    db
                        .insertInto(SHOW_ORDER)
                        .set(SHOW_ORDER.METADATA_ID, version.metadataId)
                        .set(SHOW_ORDER.APPLIED_ORDER, "dvd")
                        .awaitFirstOrNull()
                    approve(add(forShow(1)), version).granted.shouldBeEmpty()
                    approve(add(forShow(1, USER_2).copy(episodeOrder = "dvd")), version).granted shouldHaveSize 2
                }
            }

            test("a season that was turned off before is downloaded, and one that is turned off later isn't") {
                with(requests) {
                    val version = addShow()

                    suspend fun turnOff(
                        season: Int,
                        at: Instant,
                    ) = MonitoringChoiceDao(db).change(
                        version.metadataId,
                        MonitoringChange(seasons = listOf(MonitoredSeasonRow(version.metadataId, season, "", false, at, ADMIN))),
                    )
                    turnOff(1, NOW - 1.minutes)
                    turnOff(2, NOW + 1.minutes)
                    approve(add(forShow()), version).granted.map { it.value }.toSet() shouldBe setOf("show-s1e1", "show-s1e2")
                }
            }

            test("the version can be another one as long as it's there") {
                with(requests) {
                    val version = addMovie()
                    change(version, "movie") { it.copy(fileState = WantedFileState.GONE) }
                    val before = item(version, "movie")
                    val otherLibrary = library.addDirectory(MediaKind.MOVIE).libraryId.shouldNotBeNull()
                    val other = createWantedVersion(version.metadataId, otherLibrary, index = 2).copy(isMonitored = false)
                    titles.add(createWantedTitle(version.metadataId), other)
                    items.add(listOf(createWantedItem(other)))
                    val request = add(createMediaRequest(USER_1))
                    approve(request, version)
                    findGranted(version) shouldBe listOf("movie")

                    dao.prepare(listOf(request.id!!), other.id, NOW + 1.minutes).single().run {
                        versionId shouldBe other.id
                        preparedAt shouldBe NOW + 1.minutes
                        grantedAt shouldBe NOW
                        activeGrant.shouldBeNull()
                    }
                    item(version, "movie").run {
                        fileState shouldBe before.fileState
                        requestGrantedAt.shouldBeNull()
                    }
                    findGranted(other).shouldBeEmpty()
                    dao.grant(request.id!!, NOW, emptySet(), NOW).shouldNotBeNull().granted shouldHaveSize 1
                    findGranted(other) shouldBe listOf("movie")

                    db.deleteFrom(WANTED_VERSION).where(WANTED_VERSION.ID.eq(version.id)).awaitFirstOrNull()
                    dao.prepare(listOf(request.id!!), version.id, NOW).shouldBeEmpty()
                    find(request).versionId shouldBe other.id
                    db.deleteFrom(WANTED_VERSION).where(WANTED_VERSION.ID.eq(other.id)).awaitFirstOrNull()
                    // Somebody has removed it, which is known because it was prepared.
                    find(request).run {
                        versionId.shouldBeNull()
                        preparedAt.shouldNotBeNull()
                    }
                    dao.grant(request.id!!, NOW, emptySet(), NOW).shouldBeNull()
                    dao
                        .move(
                            listOf(request.id!!),
                            setOf(RequestState.STARTING),
                            NOW,
                        ) { it.copy(preparedAt = null) }
                        .single()
                        .preparedAt
                        .shouldBeNull()
                }
            }

            test("the grant of a movie ends when it's here, and that of a show stays") {
                with(requests) {
                    val movie = addMovie()
                    val show = addShow()
                    val requests = listOf(add(createMediaRequest(USER_1)), add(forShow(1)))
                    approve(requests[0], movie)
                    approve(requests[1], show)
                    change(movie, "movie") { it.copy(fileState = WantedFileState.COMPLETE, requestGrantedAt = null) }
                    val moved = dao.move(requests.map { it.id!! }, setOf(RequestState.STARTING), NOW) {
                        it.copy(state = RequestState.AVAILABLE, readyAt = NOW)
                    }
                    moved.map { it.grantedAt } shouldBe listOf(null, NOW)
                    moved.map { it.activeGrant } shouldBe listOf(null, NOW)
                    item(movie, "movie").fileState shouldBe WantedFileState.COMPLETE
                    findGranted(show) shouldBe listOf("show-s1e1", "show-s1e2")
                }
            }
        }

        context("no") {
            test("a denied request leaves everything as it was before") {
                with(requests) {
                    listOf(false, true).forEach { isMonitored ->
                        val version = if (isMonitored) addShow(isMonitored = true) else addMovie()
                        val ids = items.findByVersions(listOf(version.id)).map { it.metadataId.value }.sorted()
                        val gone = ids.first { !it.contains("s0") }
                        change(version, gone) {
                            it.copy(fileState = WantedFileState.GONE, keepsFile = true, suggestsBecause = SuggestReason.EXISTING)
                        }
                        if (isMonitored) {
                            change(version, "show-s1e2") { it.copy(suggestsBecause = SuggestReason.CANCELLED, nextSearchAt = NOW + 1.days) }
                        }
                        val before = items.findByVersions(listOf(version.id)).sortedBy { it.metadataId.value }
                        val request = add(if (isMonitored) forShow() else createMediaRequest(USER_1))
                        approve(request, version)
                        item(version, gone).run {
                            fileState shouldBe WantedFileState.NONE
                            suggestsBecause.shouldBeNull()
                        }

                        end(request, RequestState.DENIED, "Not now").run {
                            failures.shouldBeEmpty()
                            left.shouldBeEmpty()
                            ended.single().run {
                                state shouldBe RequestState.DENIED
                                answer shouldBe "Not now"
                                decidedBy shouldBe ADMIN
                                decidedAt shouldBe NOW + 1.hours
                                news shouldBe RequestNews.DENIED
                                grantedAt.shouldBeNull()
                                appliedAt.shouldBeNull()
                                changedItems.shouldBeNull()
                            }
                        }
                        val after = items.findByVersions(listOf(version.id)).sortedBy { it.metadataId.value }
                        // When something was tried doesn't matter as long as nobody looks for it.
                        after.map { it.copy(attemptsResetAt = null, releasesResetAt = null) } shouldBe before
                    }
                }
            }

            test("what nobody wants anymore isn't searched, and what is monitored goes on") {
                with(requests) {
                    val version = addShow(isMonitored = true)
                    change(version, "show-s1e1") { it.copy(isMonitored = false) }
                    val request = add(forShow(1))
                    approve(request, version)
                    change(version, "show-s1e1", "show-s1e2", "show-s2e1") { it.copy(nextSearchAt = NOW) }
                    end(request, RequestState.WITHDRAWN)
                        .ended
                        .single()
                        .news
                        .shouldBeNull()
                    item(version, "show-s1e1").nextSearchAt.shouldBeNull()
                    item(version, "show-s1e2").nextSearchAt shouldBe NOW
                    item(version, "show-s2e1").nextSearchAt shouldBe NOW
                    findGranted(version).shouldBeEmpty()
                }
            }

            test("what another request asks for goes on, and is taken back with that one") {
                with(requests) {
                    val version = addShow()
                    change(version, "show-s1e1", "show-s2e1") { it.copy(fileState = WantedFileState.GONE) }
                    val all = add(forShow())
                    val season = add(forShow(1, USER_2))
                    approve(all, version)
                    approve(season, version, NOW + 1.minutes)

                    end(all, RequestState.DENIED)
                    findGranted(version) shouldBe listOf("show-s1e1", "show-s1e2")
                    item(version, "show-s1e1").fileState shouldBe WantedFileState.NONE
                    item(version, "show-s2e1").fileState shouldBe WantedFileState.GONE
                    find(season).changedItems shouldBe listOf(GrantedItemChange(MetadataId("show-s1e1"), wasGone = true))

                    end(season, RequestState.DENIED)
                    item(version, "show-s1e1").fileState shouldBe WantedFileState.GONE
                    findGranted(version).shouldBeEmpty()
                }
            }

            test("requests that end together take back everything") {
                with(requests) {
                    val version = addMovie()
                    change(version, "movie") { it.copy(fileState = WantedFileState.GONE) }
                    val both = listOf(add(createMediaRequest(USER_1)), add(createMediaRequest(USER_2)))
                    both.forEach { approve(it, version) }
                    dao.end(both.map { it.id!! }, RequestState.DENIED, version.metadataId, ADMIN, NOW).ended shouldHaveSize 2
                    item(version, "movie").fileState shouldBe WantedFileState.GONE
                }
            }

            test("nothing is denied that loads or is here") {
                with(requests) {
                    val version = addShow()
                    val first = add(forShow(1))
                    val second = add(forShow(2, USER_2))
                    listOf(first, second).forEach { approve(it, version) }
                    val states = listOf(
                        AcquisitionState.SENDING,
                        AcquisitionState.CHECKING,
                        AcquisitionState.DOWNLOADING,
                        AcquisitionState.IMPORTING,
                        AcquisitionState.NEEDS_ATTENTION,
                    )
                    val download = addDownload(version, "show-s1e1", "show-s2e1")
                    states.forEach { state ->
                        setState(download, state)
                        val before = find(first)
                        listOf(RequestState.DENIED, RequestState.WITHDRAWN).forEach {
                            end(first, it).failures shouldBe mapOf(first.id to RequestProblem.DOWNLOAD_STARTED)
                        }
                        find(first) shouldBe before
                    }
                    findGranted(version) shouldHaveSize 4
                    setState(download, AcquisitionState.FAILED)
                    end(first, RequestState.DENIED).failures.shouldBeEmpty()
                    dao.move(listOf(second.id!!), setOf(RequestState.STARTING), NOW) { it.copy(readyAt = NOW) }
                    end(second, RequestState.DENIED).failures shouldBe mapOf(second.id to RequestProblem.DOWNLOAD_STARTED)
                }
            }

            test("nothing is denied that loads for the second version") {
                with(requests) {
                    val version = addShow()
                    val second = addSecond(version)
                    val request = add(forShow(1))
                    approve(request, version)
                    val download = addDownload(second, "show-s2e1")
                    val other = addDownload(second, "show-s1e1", id = "other")
                    listOf(RequestState.DENIED, RequestState.WITHDRAWN).forEach {
                        end(request, it).failures shouldBe mapOf(request.id to RequestProblem.DOWNLOAD_STARTED)
                    }
                    setState(other, AcquisitionState.FAILED)
                    acquisitions.find(download.id)?.state shouldBe AcquisitionState.DOWNLOADING
                    end(request, RequestState.DENIED).failures.shouldBeEmpty()
                    findGranted(second).shouldBeEmpty()
                }
            }

            test("the search for the second version of a movie can be stopped, for everybody on their own") {
                with(requests) {
                    val version = addMovie()
                    val second = addSecond(version)
                    val both = listOf(USER_1, USER_2).map { add(createMediaRequest(it)) }
                    both.forEach {
                        approve(it, version)
                        setReady(it, version)
                    }
                    findGranted(version).shouldBeEmpty()
                    findGranted(second) shouldBe listOf("movie")
                    both.forEachIndexed { index, request ->
                        findGranted(second) shouldHaveSize 1
                        end(request, RequestState.AVAILABLE).ended.single().news shouldBe RequestNews.READY
                        end(request, RequestState.AVAILABLE).failures shouldBe mapOf(request.id to RequestProblem.ALREADY_DECIDED)
                        findGranted(second) shouldHaveSize 1 - index
                    }
                    item(second, "movie").nextSearchAt.shouldBeNull()
                }
            }

            test("nothing is stopped once the second version of a movie has a file") {
                with(requests) {
                    val version = addMovie()
                    val second = addSecond(version)
                    val request = add(createMediaRequest(USER_1))
                    approve(request, version)
                    setReady(request, version)
                    change(second, "movie") { it.copy(fileState = WantedFileState.COMPLETE) }
                    end(request, RequestState.AVAILABLE).failures shouldBe mapOf(request.id to RequestProblem.ALREADY_DECIDED)
                }
            }

            test("the second version of a movie isn't looked for when nobody has granted the first one") {
                with(requests) {
                    val version = addMovie()
                    val second = addSecond(version)
                    val request = add(createMediaRequest(USER_1))
                    dao.prepare(listOf(request.id!!), version.id, NOW)
                    setReady(request, version)
                    items.findByVersions(listOf(second.id)).size shouldBe 1
                    dao
                        .findGrants(listOf(second.id))
                        .values
                        .flatten()
                        .mapNotNull { it.activeGrant }
                        .shouldBeEmpty()
                    end(request, RequestState.AVAILABLE).failures shouldBe mapOf(request.id to RequestProblem.ALREADY_DECIDED)
                }
            }

            test("nothing more comes of the second version once the user can't have the movie anymore") {
                with(requests) {
                    val version = addMovie()
                    val second = addSecond(version)
                    val request = add(createMediaRequest(USER_1))
                    approve(request, version)
                    setReady(request, version)
                    findGranted(second) shouldHaveSize 1
                    dao.suspend(listOf(request.id!!), NOW + 1.hours).single().run {
                        state shouldBe RequestState.AVAILABLE
                        suspendedAt shouldBe NOW + 1.hours
                    }
                    findGranted(second).shouldBeEmpty()
                    dao.suspend(listOf(request.id!!), NOW + 2.hours).shouldBeEmpty()
                }
            }

            test("turning the first version off ends an open grant for both") {
                with(requests) {
                    val version = addShow()
                    val second = addSecond(version)
                    approve(add(forShow(1)), version)
                    listOf(version, second).forEach { findGranted(it) shouldHaveSize 2 }
                    titles.setMonitored(listOf(version.id), false, NOW)
                    listOf(version, second).forEach { findGranted(it).shouldBeEmpty() }
                }
            }

            test("a download of something else doesn't matter") {
                with(requests) {
                    val version = addShow()
                    val request = add(forShow(1))
                    approve(request, version)
                    addDownload(version, "show-s2e1", "show-s0e1")
                    end(request, RequestState.DENIED).failures.shouldBeEmpty()
                }
            }

            test("a deleted title that loads stays away only when nothing loads anymore") {
                with(requests) {
                    val version = addShow()
                    change(version, "show-s1e1", "show-s1e2") { it.copy(fileState = WantedFileState.GONE) }
                    val request = add(forShow(1))
                    approve(request, version)
                    addDownload(version, "show-s1e1")
                    dao.move(listOf(request.id!!), setOf(RequestState.STARTING), NOW) { it.copy(readyAt = NOW) }
                    end(request, RequestState.AVAILABLE).ended shouldHaveSize 1
                    item(version, "show-s1e1").fileState shouldBe WantedFileState.NONE
                    item(version, "show-s1e2").fileState shouldBe WantedFileState.GONE
                    findGranted(version).shouldBeEmpty()
                }
            }

            test("the rest can be stopped once something is here, and only as long as it goes on") {
                with(requests) {
                    val version = addShow()
                    val request = add(forShow())
                    end(request, RequestState.AVAILABLE).failures shouldBe mapOf(request.id to RequestProblem.ALREADY_DECIDED)
                    approve(request, version)
                    end(request, RequestState.AVAILABLE).failures shouldBe mapOf(request.id to RequestProblem.ALREADY_DECIDED)
                    findGranted(version) shouldHaveSize 4
                    dao.move(listOf(request.id!!), setOf(RequestState.STARTING), NOW) { it.copy(readyAt = NOW) }
                    end(request, RequestState.AVAILABLE).ended.single().run {
                        state shouldBe RequestState.AVAILABLE
                        news shouldBe RequestNews.READY
                        grantedAt.shouldBeNull()
                    }
                    findGranted(version).shouldBeEmpty()
                    end(request, RequestState.AVAILABLE).failures shouldBe mapOf(request.id to RequestProblem.ALREADY_DECIDED)
                    // What was here before anybody asked can be all that was released.
                    val covered = add(forShow(2, USER_2).copy(state = RequestState.AVAILABLE, grantedAt = NOW))
                    end(covered, RequestState.AVAILABLE).failures.shouldBeEmpty()
                    end(covered, RequestState.DENIED).failures shouldBe mapOf(covered.id to RequestProblem.DOWNLOAD_STARTED)
                }
            }

            test("a decision is final, and requests that belong to another title by now are left") {
                with(requests) {
                    val request = add(createMediaRequest(USER_1))
                    val version = addMovie()
                    val prepared = add(createMediaRequest(USER_2))
                    dao.prepare(listOf(prepared.id!!), version.id, NOW)
                    dao.end(listOf(request.id!!, prepared.id!!, 99), RequestState.DENIED, null, ADMIN, NOW).run {
                        ended.map { it.id } shouldBe listOf(request.id)
                        left shouldBe setOf(prepared.id)
                        failures shouldBe mapOf(99 to RequestProblem.REQUEST_NOT_FOUND)
                    }
                    find(prepared).state shouldBe RequestState.OPEN
                    end(request, RequestState.WITHDRAWN).failures shouldBe mapOf(request.id to RequestProblem.ALREADY_DECIDED)
                }
            }

            test("no other release is tried for what was chosen by hand") {
                with(requests) {
                    val version = addShow()
                    val request = add(forShow(1))
                    dao.prepare(listOf(request.id!!), version.id, NOW)
                    dao.move(listOf(request.id!!), setOf(RequestState.OPEN), NOW) { it.copy(state = RequestState.STARTING, chosenAt = NOW) }

                    suspend fun fail(
                        id: String,
                        vararg episodes: String,
                        requestIds: List<Int>? = null,
                        change: (AcquisitionRow) -> AcquisitionRow = { it },
                    ): AcquisitionId {
                        searches.save(
                            createReleaseSearch(ReleaseSearchId(id), version).copy(requestIds = requestIds),
                            listOf(createReleaseSearchResult(ReleaseSearchId(id), 1)),
                        )
                        return addDownload(version, *episodes, id = id, state = AcquisitionState.FAILED) {
                            change(it.copy(searchId = ReleaseSearchId(id), createdAt = NOW + 1.seconds))
                        }.id
                    }
                    val ids = listOf(request.id!!)
                    val chosen = fail("chosen", "show-s1e1", requestIds = ids)
                    // Before another one was picked.
                    val before = fail("before", "show-s1e3", requestIds = ids) { it.copy(createdAt = NOW - 1.days) }
                    val others = listOf(
                        fail("without a request", "show-s1e2"),
                        fail("by the server", "show-s1e2") { it.copy(chosenBy = ChosenBy.SERVER) },
                        fail("other request", "show-s2e1", requestIds = listOf(request.id!! + 1)),
                    )
                    searches.findWithoutNext() shouldHaveSize 5

                    end(request, RequestState.DENIED).failures.shouldBeEmpty()
                    searches.findWithoutNext().map { it.id }.toSet() shouldBe others.toSet()
                    listOf(chosen, before).forEach { acquisitions.find(it)?.gaveUpAt shouldBe NOW + 1.hours }
                }
            }

            test("a release that was chosen for two users is tried until both are denied") {
                with(requests) {
                    val version = addMovie()
                    val both = listOf(add(createMediaRequest(USER_1)), add(createMediaRequest(USER_2)))
                    dao.prepare(both.map { it.id!! }, version.id, NOW)
                    dao.move(both.map { it.id!! }, setOf(RequestState.OPEN), NOW) { it.copy(state = RequestState.STARTING, chosenAt = NOW) }
                    val search = ReleaseSearchId("search")
                    searches.save(
                        createReleaseSearch(search, version).copy(requestIds = both.map { it.id!! }),
                        listOf(createReleaseSearchResult(search, 1)),
                    )
                    addDownload(
                        version,
                        "movie",
                        state = AcquisitionState.FAILED,
                    ) { it.copy(searchId = search, createdAt = NOW + 1.seconds) }
                    end(both[0], RequestState.WITHDRAWN).ended shouldHaveSize 1
                    searches.findWithoutNext() shouldHaveSize 1
                    end(both[1], RequestState.WITHDRAWN).ended shouldHaveSize 1
                    searches.findWithoutNext().shouldBeEmpty()
                }
            }

            test("nothing starts anymore for an account that is deleted") {
                with(requests) {
                    val version = addMovie()
                    change(version, "movie") { it.copy(fileState = WantedFileState.GONE) }
                    val request = add(createMediaRequest(USER_1).copy(decidedBy = USER_2))
                    val decided = add(createMediaRequest(USER_2).copy(state = RequestState.DENIED, decidedBy = USER_1))
                    approve(request, version)
                    UserDao(db).deleteUser(USER_1) shouldBe DeleteUserResult.DELETED
                    findGranted(version).shouldBeEmpty()
                    item(version, "movie").fileState shouldBe WantedFileState.GONE
                    dao.find(request.id!!).shouldBeNull()
                    find(decided).decidedBy.shouldBeNull()
                }
            }

            test("turning a version off ends what was asked for in it") {
                with(requests) {
                    val version = addMovie()
                    val request = add(createMediaRequest(USER_1))
                    approve(request, version)
                    db.endGrantsOfVersions(listOf(version.id))
                    findGranted(version).shouldBeEmpty()
                    find(request).run {
                        state shouldBe RequestState.STARTING
                        grantedAt.shouldBeNull()
                    }
                }
            }

            test("turning a version off by hand does the same, and one that is turned on goes on") {
                with(requests) {
                    val version = addMovie()
                    val request = add(createMediaRequest(USER_1))
                    approve(request, version)
                    AutomationStateDao(db).findRequestedVersions() shouldBe setOf(version.id)
                    titles.setMonitored(listOf(version.id), isMonitored = true, now = NOW)
                    findGranted(version) shouldBe listOf("movie")
                    titles.setMonitored(listOf(version.id), isMonitored = false, now = NOW)
                    findGranted(version).shouldBeEmpty()
                    find(request).grantedAt.shouldBeNull()
                    AutomationStateDao(db).findRequestedVersions().shouldBeEmpty()
                }
            }

            test("a season that is turned off later isn't downloaded from then on") {
                with(requests) {
                    val version = addShow()
                    approve(add(forShow()), version)
                    findGranted(version) shouldHaveSize 4
                    val off = MonitoredSeasonRow(version.metadataId, 2, "", false, NOW + 1.minutes, ADMIN)
                    MonitoringChoiceDao(db).change(version.metadataId, MonitoringChange(seasons = listOf(off)))
                    findGranted(version) shouldBe listOf("show-s1e1", "show-s1e2")
                }
            }

            test("nobody writes back a grant that has ended, or one that nobody has given") {
                with(requests) {
                    val version = addMovie()
                    val request = add(createMediaRequest(USER_1))
                    approve(request, version)
                    val old = item(version, "movie")
                    end(request, RequestState.DENIED).failures.shouldBeEmpty()
                    items.updateAll(version.id) { old.copy(keepsFile = true) }
                    change(version, "movie") { it.copy(requestGrantedAt = NOW) }
                    items.saveEpisodes(version.id, emptyList()) { it.copy(requestGrantedAt = NOW) }
                    item(version, "movie").run {
                        keepsFile shouldBe true
                        requestGrantedAt.shouldBeNull()
                    }
                }
            }

            test("what is only wanted from now on is still downloaded for a request, and only suggested once that has ended") {
                with(requests) {
                    val version = addMovie(isMonitored = true)
                    change(version, "movie") { it.copy(availableAt = NOW - 9.days) }
                    val request = add(createMediaRequest(USER_1))
                    approve(request, version)
                    AutomationStateDao(db).turnOn(includesMissing = false, now = NOW)
                    item(version, "movie").run {
                        requestGrantedAt.shouldNotBeNull()
                        suggestsBecause.shouldBeNull()
                    }
                    change(version, "movie") { it.copy(suggestsBecause = SuggestReason.ADDED_LATER) }
                    item(version, "movie").suggestsBecause.shouldBeNull()
                    end(request, RequestState.DENIED).failures.shouldBeEmpty()
                    (item(version, "movie").suggestsBecause in setOf(SuggestReason.EXISTING, SuggestReason.ADDED_LATER)) shouldBe true
                }
            }

            test("what loads after a request has ended isn't replaced when it fails") {
                with(requests) {
                    val version = addShow()
                    val request = add(forShow(1))
                    approve(request, version)
                    val search = ReleaseSearchId("search")
                    searches.save(
                        createReleaseSearch(search, version).copy(requestIds = listOf(request.id!!)),
                        listOf(createReleaseSearchResult(search, 1)),
                    )
                    val download = addDownload(version, "show-s1e1") { it.copy(searchId = search) }
                    dao.move(listOf(request.id!!), setOf(RequestState.STARTING), NOW) { it.copy(readyAt = NOW) }
                    end(request, RequestState.AVAILABLE).ended shouldHaveSize 1
                    setState(download, AcquisitionState.FAILED)
                    searches.findWithoutNext().shouldBeEmpty()
                }
            }

            test("a deleted title doesn't come back by itself when its download fails after the end") {
                with(requests) {
                    val version = addShow(isMonitored = true)
                    change(version, "show-s1e1") { it.copy(fileState = WantedFileState.GONE) }
                    val request = add(forShow(1))
                    approve(request, version)
                    addDownload(version, "show-s1e1")
                    dao.move(listOf(request.id!!), setOf(RequestState.STARTING), NOW) { it.copy(readyAt = NOW) }
                    end(request, RequestState.AVAILABLE).ended shouldHaveSize 1
                    item(version, "show-s1e1").run {
                        fileState shouldBe WantedFileState.NONE
                        suggestsBecause shouldBe SuggestReason.DELETED
                    }
                    item(version, "show-s1e2").suggestsBecause.shouldBeNull()
                }
            }

            test("what was only suggested gets no better file by itself after its request") {
                with(requests) {
                    val version = addShow(isMonitored = true)
                    change(version, "show-s1e1") { it.copy(suggestsBecause = SuggestReason.EXISTING) }
                    val request = add(forShow(1))
                    approve(request, version)
                    change(version, "show-s1e1", "show-s1e2") {
                        it.copy(fileState = WantedFileState.BELOW_TARGET, requestGrantedAt = null)
                    }
                    item(version, "show-s1e1").suggestsBecause shouldBe SuggestReason.EXISTING
                    item(version, "show-s1e2").suggestsBecause.shouldBeNull()
                    // A person has allowed it since.
                    change(version, "show-s1e1") { it.copy(suggestsBecause = null) }
                    end(request, RequestState.DENIED)
                    item(version, "show-s1e1").suggestsBecause.shouldBeNull()
                }
            }

            test("a season that was turned off stays off when the choices for the show change") {
                with(requests) {
                    val version = addShow()
                    approve(add(forShow()), version)
                    val choices = MonitoringChoiceDao(db)

                    suspend fun choose(
                        season: Int,
                        isMonitored: Boolean,
                        minutes: Int,
                        order: String = "",
                    ) = MonitoredSeasonRow(version.metadataId, season, order, isMonitored, NOW + minutes.minutes, ADMIN).let {
                        choices.change(version.metadataId, MonitoringChange(seasons = listOf(it)))
                    }
                    choose(1, false, minutes = 1)
                    choices.change(version.metadataId, MonitoringChange(removesAll = true))
                    findGranted(version) shouldBe listOf("show-s2e1", "show-s2e2")
                    choose(1, true, minutes = 2)
                    findGranted(version) shouldHaveSize 4
                    choose(2, false, minutes = 3)
                    choose(1, true, minutes = 4, order = "dvd")
                    choices.change(version.metadataId, MonitoringChange(removesAll = true))
                    findGranted(version) shouldBe listOf("show-s1e1", "show-s1e2")
                }
            }

            test("only a person brings back what somebody has cancelled") {
                with(requests) {
                    val version = addShow()
                    change(version, "show-s1e1") { it.copy(suggestsBecause = SuggestReason.CANCELLED) }
                    val asked = add(
                        forShow(1).copy(needsApproval = false, state = RequestState.STARTING, grantedAt = NOW),
                    )
                    dao.prepare(listOf(asked.id!!), version.id, NOW)
                    dao.grant(asked.id!!, NOW, emptySet(), NOW).shouldNotBeNull()
                    item(version, "show-s1e1").run {
                        suggestsBecause shouldBe SuggestReason.CANCELLED
                        attemptsResetAt.shouldBeNull()
                    }
                    approve(add(forShow(1, USER_2)), version, NOW + 1.minutes)
                    item(version, "show-s1e1").suggestsBecause.shouldBeNull()
                }
            }

            test("a grant can rest, and leaves out what was deleted or cancelled meanwhile") {
                with(requests) {
                    val version = addShow()
                    val request = add(forShow())
                    approve(request, version)
                    dao.suspend(listOf(request.id!!), NOW + 1.minutes).single().run {
                        state shouldBe RequestState.STARTING
                        grantedAt shouldBe NOW
                        activeGrant.shouldBeNull()
                    }
                    findGranted(version).shouldBeEmpty()
                    dao.suspend(listOf(request.id!!), NOW + 2.minutes).shouldBeEmpty()
                    change(version, "show-s1e1") { it.copy(fileState = WantedFileState.GONE) }
                    change(version, "show-s1e2") { it.copy(suggestsBecause = SuggestReason.CANCELLED) }

                    dao.grant(request.id!!, NOW, emptySet(), NOW + 3.minutes).shouldNotBeNull()
                    find(request).activeGrant.shouldNotBeNull()
                    item(version, "show-s1e1").fileState shouldBe WantedFileState.GONE
                    item(version, "show-s1e2").suggestsBecause shouldBe SuggestReason.CANCELLED
                    findGranted(version) shouldBe listOf("show-s1e2", "show-s2e1", "show-s2e2")
                }
            }

            test("when a grant counts again, something that was deleted meanwhile is asked about first") {
                with(requests) {
                    val version = addShow()
                    val request = add(forShow().copy(needsApproval = false, state = RequestState.STARTING, grantedAt = NOW))
                    val id = request.id!!
                    dao.prepare(listOf(id), version.id, NOW)
                    dao.grant(id, NOW, emptySet(), NOW).shouldNotBeNull()
                    dao.suspend(listOf(id), NOW + 1.minutes)
                    change(version, "show-s1e1") { it.copy(fileState = WantedFileState.GONE) }
                    dao.grant(id, NOW, emptySet(), NOW + 2.minutes).shouldNotBeNull().gone shouldBe setOf(MetadataId("show-s1e1"))
                    find(request).run {
                        state shouldBe RequestState.OPEN
                        issue shouldBe RequestIssue.WAS_DELETED
                    }
                    findGranted(version).shouldBeEmpty()
                }
            }

            test("a release that was chosen by hand has no successor once the account is deleted") {
                with(requests) {
                    val version = addMovie()
                    val request = add(createMediaRequest(USER_1))
                    dao.prepare(listOf(request.id!!), version.id, NOW)
                    val search = ReleaseSearchId("search")
                    searches.save(
                        createReleaseSearch(search, version).copy(requestIds = listOf(request.id!!)),
                        listOf(createReleaseSearchResult(search, 1)),
                    )
                    addDownload(version, "movie", state = AcquisitionState.FAILED) { it.copy(searchId = search) }
                    searches.findWithoutNext() shouldHaveSize 1
                    UserDao(db).deleteUser(USER_1) shouldBe DeleteUserResult.DELETED
                    searches.findWithoutNext().shouldBeEmpty()
                }
            }

            test("a title that is removed takes nothing of the request with it") {
                with(requests) {
                    val version = addMovie()
                    val request = add(createMediaRequest(USER_1).copy(title = "Movie"))
                    approve(request, version)
                    db.deleteFrom(METADATA).where(METADATA.ID.eq(version.metadataId)).awaitFirstOrNull()
                    find(request).run {
                        title shouldBe "Movie"
                        metadataId.shouldBeNull()
                        versionId.shouldBeNull()
                    }
                    dao.move(listOf(request.id!!), setOf(RequestState.STARTING), NOW) { it.copy(state = RequestState.ENDED) }.single().run {
                        news shouldBe RequestNews.ENDED
                        grantedAt.shouldBeNull()
                    }
                }
            }

            test("withdrawn requests are forgotten after a while") {
                with(requests) {
                    val all = (1..3).map { add(createMediaRequest(USER_1, "$it")) }
                    dao.end(listOf(all[0].id!!), RequestState.WITHDRAWN, null, USER_1, NOW - 31.days)
                    dao.end(listOf(all[1].id!!), RequestState.WITHDRAWN, null, USER_1, NOW)
                    dao.end(listOf(all[2].id!!), RequestState.DENIED, null, ADMIN, NOW - 31.days)
                    dao.deleteWithdrawn(NOW - 30.days)
                    dao.findAll(all.map { it.id!! }).map { it.remoteId } shouldBe listOf("2", "3")
                }
            }
        }

        context("what can be played") {
            suspend fun setCreated(
                id: MediaLinkId,
                at: Instant,
            ) {
                db
                    .update(MEDIA_LINK)
                    .set(MEDIA_LINK.CREATED_AT, at)
                    .where(MEDIA_LINK.ID.eq(id))
                    .awaitFirstOrNull()
            }

            /** Says that a download has brought the file. */
            suspend fun Requests.setImported(
                file: MediaLinkId,
                titleId: MetadataId,
                at: Instant,
                replaced: List<MediaLinkId> = emptyList(),
            ) {
                val id = AcquisitionId("import-$file")
                acquisitions.insert(createAcquisition(id.value, titleId, infoHash = id.value), listOf(titleId))
                acquisitions.saveFiles(id, listOf(createAcquisitionFile(id, metadataIds = listOf(titleId)).copy(mediaLinkId = file)))
                acquisitions.addReplaced(replaced.map { AcquisitionReplacedFileRow(id, it, 0, recycledId = null, isDone = true) })
                MediaLinkReleaseDao(db).save(
                    MediaLinkReleaseRow(file, acquisitionId = id, origin = ReleaseOrigin.IMPORTED, importedAt = at),
                )
            }

            test("movies and each episode of a file, since the first of their files") {
                with(requests) {
                    val movie = library.addMovie("movie", hasFile = false)
                    val show = library.addShow("show", mapOf(1 to 3), hasFile = { _, _ -> false })
                    setCreated(library.addFile(movie), NOW)
                    setCreated(library.addFile(movie), NOW - 1.days)
                    setCreated(library.addFile(listOf(MetadataId("show-s1e1"), MetadataId("show-s1e2")), show), NOW)
                    library.addExtra(show)
                    dao.findPlayable(listOf(movie, show, show, MetadataId("other")), ContentAccess.All) shouldBe
                        mapOf(movie to NOW - 1.days, MetadataId("show-s1e1") to NOW, MetadataId("show-s1e2") to NOW)
                    dao.findPlayable(emptyList(), ContentAccess.All).shouldBeEmpty()
                }
            }

            test("only in libraries of the user, for their age and with files that are there") {
                with(requests) {
                    val movie = library.addMovie("movie", minAge = 16)
                    val missing = library.addMovie("missing")
                    db
                        .update(MEDIA_LINK)
                        .set(MEDIA_LINK.MISSING_SINCE, NOW.toEpochMilliseconds())
                        .where(MEDIA_LINK.METADATA_ID.eq(missing))
                        .awaitFirstOrNull()
                    val own = library.libraryId(MediaKind.MOVIE)

                    suspend fun find(access: ContentAccess) = dao.findPlayable(listOf(movie, missing), access).keys
                    find(ContentAccess.All) shouldBe setOf(movie)
                    find(ContentAccess(libraryIds = setOf(own))) shouldBe setOf(movie)
                    find(ContentAccess(libraryIds = emptySet())).shouldBeEmpty()
                    find(ContentAccess(maxAge = 12)).shouldBeEmpty()
                    find(ContentAccess(maxAge = 16)) shouldBe setOf(movie)
                }
            }

            test("a deleted title that comes back is new, although its record isn't") {
                with(requests) {
                    val movie = library.addMovie("movie", hasFile = false)
                    val file = library.addFile(movie)
                    setCreated(file, NOW - 9.days)
                    setImported(file, movie, NOW)
                    dao.findPlayable(listOf(movie), ContentAccess.All) shouldBe mapOf(movie to NOW)
                }
            }

            test("a better file isn't new") {
                with(requests) {
                    val movie = library.addMovie("movie", hasFile = false)
                    val old = library.addFile(movie)
                    setCreated(old, NOW - 9.days)
                    val better = library.addFile(movie)
                    setCreated(better, NOW)
                    setImported(better, movie, NOW, replaced = listOf(old))
                    db
                        .update(
                            MEDIA_LINK,
                        ).set(MEDIA_LINK.MISSING_SINCE, NOW.toEpochMilliseconds())
                        .where(MEDIA_LINK.ID.eq(old))
                        .awaitFirstOrNull()
                    dao.findPlayable(listOf(movie), ContentAccess.All) shouldBe mapOf(movie to NOW - 9.days)
                    // Nobody knows since when there was one, but it was there before.
                    db.deleteFrom(MEDIA_LINK).where(MEDIA_LINK.ID.eq(old)).awaitFirstOrNull()
                    dao.findPlayable(listOf(movie), ContentAccess.All) shouldBe mapOf(movie to Instant.DISTANT_PAST)
                }
            }

            test("a better file at the same place isn't new either") {
                with(requests) {
                    val movie = library.addMovie("movie", hasFile = false)
                    val file = library.addFile(movie)
                    setCreated(file, NOW - 9.days)
                    setImported(file, movie, NOW, replaced = listOf(file))
                    dao.findPlayable(listOf(movie), ContentAccess.All) shouldBe mapOf(movie to NOW - 9.days)
                    db.update(MEDIA_LINK_RELEASE).setNull(MEDIA_LINK_RELEASE.IMPORTED_AT).awaitFirstOrNull()
                    dao.findPlayable(listOf(movie), ContentAccess.All) shouldBe mapOf(movie to NOW - 9.days)
                }
            }
        }
    })

/** With several connections, like the server has them. */
class MediaRequestConcurrencyTest :
    FunSpec({
        val db by bindPooledTestDatabase()
        val requests by bindForTest({ Requests(db) })
        beforeTest { requests.addUsers() }

        suspend fun <T> atOnce(actions: List<suspend () -> T>): List<T> =
            withContext(Dispatchers.IO) { actions.map { action -> async { action() } }.awaitAll() }

        test("a user who asks several times at once gets one request") {
            with(requests) {
                repeat(5) { round ->
                    val results = atOnce(List(8) { suspend { dao.create(createMediaRequest(USER_1, "$round"), dailyLimit = 20) } })
                    results.filterIsInstance<CreateRequestResult.Created>() shouldHaveSize 1
                    results.filterIsInstance<CreateRequestResult.Present>() shouldHaveSize 7
                }
            }
        }

        test("the limit also holds for requests at once") {
            with(requests) {
                val results = atOnce(List(12) { index -> suspend { dao.create(createMediaRequest(USER_1, "$index"), dailyLimit = 5) } })
                results.filterIsInstance<CreateRequestResult.Created>() shouldHaveSize 5
                results.filterIsInstance<CreateRequestResult.TooMany>() shouldHaveSize 7
                db.selectFrom(MEDIA_REQUEST).fetch() shouldHaveSize 5
            }
        }

        test("of approving and denying at once, one wins and the other changes nothing") {
            with(requests) {
                val version = addMovie()
                repeat(20) { round ->
                    val request = add(createMediaRequest(USER_1, "$round"))
                    val id = request.id!!
                    val results = atOnce(
                        listOf(
                            suspend {
                                dao
                                    .move(listOf(id), setOf(RequestState.OPEN), NOW) {
                                        it.copy(state = RequestState.STARTING, grantedAt = NOW, decidedBy = ADMIN)
                                    }.size
                            },
                            suspend {
                                dao
                                    .move(listOf(id), setOf(RequestState.OPEN), NOW) {
                                        it.copy(state = RequestState.STARTING, chosenAt = NOW, decidedBy = USER_2)
                                    }.size
                            },
                        ),
                    )
                    results.sum() shouldBe 1
                    find(request).run { (grantedAt != null) shouldBe (chosenAt == null) }
                    end(request, RequestState.DENIED).failures.shouldBeEmpty()
                }
                findGranted(version).shouldBeEmpty()
            }
        }

        test("nothing stays granted when a request is denied while its grant is applied") {
            with(requests) {
                val version = addMovie()
                change(version, "movie") { it.copy(fileState = WantedFileState.GONE) }
                repeat(20) { round ->
                    val request = add(createMediaRequest(USER_1, "$round"))
                    val id = request.id!!
                    dao.move(listOf(id), setOf(RequestState.OPEN), NOW) { it.copy(state = RequestState.STARTING, grantedAt = NOW) }
                    dao.prepare(listOf(id), version.id, NOW)
                    atOnce(
                        listOf(
                            suspend { dao.grant(id, NOW, emptySet(), NOW).let { } },
                            suspend { dao.end(listOf(id), RequestState.DENIED, version.metadataId, ADMIN, NOW).failures.shouldBeEmpty() },
                        ),
                    )
                    find(request).state shouldBe RequestState.DENIED
                    item(version, "movie").run {
                        requestGrantedAt.shouldBeNull()
                        fileState shouldBe WantedFileState.GONE
                    }
                }
            }
        }

        test("two requests for the same that end at once take back everything") {
            with(requests) {
                val version = addMovie()
                change(version, "movie") { it.copy(fileState = WantedFileState.GONE) }
                repeat(20) { round ->
                    val both = listOf(USER_1, USER_2).map { add(createMediaRequest(it, "$round")) }
                    both.forEach { approve(it, version) }
                    item(version, "movie").requestGrantedAt shouldBe NOW
                    atOnce(both.map { suspend { end(it, RequestState.DENIED) } }).forEach { it.failures.shouldBeEmpty() }
                    item(version, "movie").run {
                        requestGrantedAt.shouldBeNull()
                        fileState shouldBe WantedFileState.GONE
                    }
                }
            }
        }
    })
