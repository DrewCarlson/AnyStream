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
package anystream.acquisition.search

import anystream.acquisition.download.FakeTorrentFile
import anystream.acquisition.provider.DownloadSource
import anystream.acquisition.provider.ReleaseProtocol
import anystream.acquisition.provider.ReleaseProviderProblem
import anystream.acquisition.tracking.MB
import anystream.acquisition.tracking.MOVIE
import anystream.acquisition.tracking.OTHER_HASH
import anystream.acquisition.tracking.magnet
import anystream.acquisition.tracking.targetOf
import anystream.db.bindPooledTestDatabase
import anystream.db.bindTestDatabase
import anystream.models.AcquisitionId
import anystream.models.AcquisitionKeptReason
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionStart
import anystream.models.AcquisitionState
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.DownloadClientId
import anystream.models.DownloadClientType
import anystream.models.MetadataId
import anystream.models.OtherReleaseState
import anystream.models.ReleaseSearchId
import anystream.models.StartObstacle
import anystream.models.UserId
import anystream.models.api.SearchReleasesBody
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private val MOVIE_SEARCH = SearchReleasesBody(targetOf("movie"))

/** From the best to the worst. */
private fun matches(count: Int) = (1..count).map { number -> match("$MOVIE$number", number) { seeders = 1_000 - number } }

/** The best result of a site is downloading. */
private suspend fun SearchFixture.start(
    count: Int = 3,
    site: FakeSite = FakeSite("site"),
): AcquisitionId {
    tracking.addClient(DownloadClientType.QBITTORRENT)
    addMovie()
    sites.add(site).has(*matches(count).toTypedArray())
    return download(MOVIE_SEARCH, "${MOVIE}1")
}

class NextReleaseTest :
    FunSpec({
        val db by bindTestDatabase()

        suspend fun SearchFixture.searchOf(id: AcquisitionId): ReleaseSearchId = tracking.row(id).searchId.shouldNotBeNull()

        test("the next release is downloaded when one was bad") {
            SearchFixture(db).run {
                val first = start()
                next.run()
                findNext(first).shouldBeNull()

                fail(first)
                next.run()
                val second = findNext(first).shouldNotBeNull()
                second.run {
                    infoHash shouldBe hash(2)
                    startedBy shouldBe AcquisitionStart.NEXT_RELEASE
                    searchId shouldBe searchOf(first)
                    versionId shouldBe tracking.row(first).versionId
                    state shouldBe AcquisitionState.SENDING
                }
                tracking.dao.findItems(second.id).map { it.metadataId.value } shouldBe listOf("movie")
                searchDao.findResults(searchOf(first)).map { it.infoHash } shouldBe listOf(hash(3))
                // Only one takes its place.
                repeat(2) { next.run() }
                tracking.dao.findEntries(ContentAccess.All).size shouldBe 1
            }
        }

        test("results that an older server has stored are used as well") {
            SearchFixture(db).run {
                val site = FakeSite("site")
                val first = start(site = site)
                db.execute("UPDATE release_search_result SET reference = NULL, link = ?", "magnet:?old".reversed())
                var link: String? = null
                site.load = {
                    link = it.link
                    magnet(checkNotNull(it.infoHash))
                }
                fail(first)
                next.run()
                findNext(first).shouldNotBeNull().infoHash shouldBe hash(2)
                link shouldBe "magnet:?old"
            }
        }

        test("the next release isn't by the person who chose the first one") {
            SearchFixture(db).run {
                val first = start()
                val person = UserId("person")
                db.execute("UPDATE release_search SET user_id = ?", person.value)
                fail(first)
                next.run()
                findNext(first).shouldNotBeNull().userId.shouldBeNull()
            }
        }

        test("only a fault of the release counts") {
            SearchFixture(db).run {
                val first = start()
                val search = searchOf(first)
                fail(first, AcquisitionReason.CLIENT_ERROR)
                next.run()
                findNext(first).shouldBeNull()
                searchDao.find(search).shouldBeNull()
            }
        }

        test("a person or the import decides about everything else") {
            SearchFixture(db).run {
                val first = start()
                val search = searchOf(first)
                tracking.states.move(first, AcquisitionState.SENDING, AcquisitionState.NEEDS_ATTENTION, AcquisitionReason.WRONG_QUALITY)
                next.run()
                findNext(first).shouldBeNull()
                searchDao.find(search).shouldNotBeNull()

                tracking.states.move(first, AcquisitionState.NEEDS_ATTENTION, AcquisitionState.CANCELLED)
                next.run()
                findNext(first).shouldBeNull()
                searchDao.find(search).shouldBeNull()
            }
        }

        test("nothing is tried after an import") {
            SearchFixture(db).run {
                val first = start()
                val search = searchOf(first)
                tracking.states.move(first, AcquisitionState.SENDING, AcquisitionState.SEEDING)
                next.run()
                searchDao.find(search).shouldBeNull()
            }
        }

        test("at most five releases are tried, also when the server starts again in between") {
            SearchFixture(db).run {
                var last = start(count = 8)
                val search = searchOf(last)
                repeat(MAX_RELEASE_ATTEMPTS - 1) { index ->
                    fail(last)
                    restart()
                    next.run()
                    last = findNext(last).shouldNotBeNull().id
                    tracking.row(last).infoHash shouldBe hash(index + 2)
                }
                searchDao.countDownloads(search) shouldBe MAX_RELEASE_ATTEMPTS
                fail(last)
                next.run()
                findNext(last).shouldBeNull()
                searchDao.find(search).shouldBeNull()
            }
        }

        test("releases that were lost don't count, and other problems of a site wait") {
            SearchFixture(db).run {
                val site = FakeSite("site")
                val first = start(count = 4, site = site)
                site.load = { release ->
                    when (release.infoHash) {
                        hash(2) -> throw siteError(ReleaseProviderProblem.NOT_FOUND)

                        // Another torrent.
                        hash(3) -> magnet(OTHER_HASH)

                        else -> throw siteError(ReleaseProviderProblem.LIMIT_REACHED)
                    }
                }
                fail(first)
                next.run()
                findNext(first).shouldBeNull()
                searchDao.findResults(searchOf(first)).map { it.infoHash } shouldBe listOf(hash(4))

                clock.advance(1.hours)
                site.load = { magnet(it.infoHash!!) }
                next.run()
                findNext(first)?.infoHash shouldBe hash(4)
            }
        }

        test("a release isn't tried again when that would post more thanks") {
            SearchFixture(db).run {
                val site = FakeSite("site")
                val first = start(count = 3, site = site)
                sites.add(site, postsThanks = true)
                site.load = { throw siteError(ReleaseProviderProblem.UNREACHABLE) }
                fail(first)
                repeat(3) {
                    next.run()
                    clock.advance(1.hours)
                }
                site.opened.groupingBy { it }.eachCount() shouldBe (1..3).associate { "$MOVIE$it" to 1 }
                findNext(first).shouldBeNull()
            }
        }

        test("another site is asked while one can't answer") {
            SearchFixture(db).run {
                val limited = FakeSite("site")
                val first = start(count = 2, site = limited)
                limited.load = { throw siteError(ReleaseProviderProblem.UNREACHABLE) }
                // Found by a search that was stored with both.
                val other = sites.add(FakeSite("other"), priority = 50)
                val rows = searchDao.findResults(searchOf(first))
                val further = rows.single().copy(position = 2, providerId = sites.findEnabled().last().id, releaseKey = "other")
                searchDao.replaceResults(searchOf(first), rows + further, clock.now())
                fail(first)
                next.run()
                findNext(first).shouldNotBeNull().providerId?.value shouldBe "other"
                limited.opened.size shouldBe 2
                other.opened.size shouldBe 1
                searchDao.findResults(searchOf(first)).shouldBeEmpty()
            }
        }

        test("a site that doesn't answer for a day ends it") {
            SearchFixture(db).run {
                val site = FakeSite("site")
                val first = start(count = 2, site = site)
                val search = searchOf(first)
                site.load = { throw siteError(ReleaseProviderProblem.BLOCKED) }
                site.answer = { throw siteError(ReleaseProviderProblem.BLOCKED) }
                fail(first)
                next.run()
                clock.advance(23.hours)
                next.run()
                searchDao.find(search).shouldNotBeNull()
                clock.advance(1.hours)
                next.run()
                searchDao.find(search).shouldBeNull()
                findNext(first).shouldBeNull()
            }
        }

        test("old results are searched again") {
            SearchFixture(db).run {
                val site = FakeSite("site")
                val first = start(count = 2, site = site)
                clock.advance(25.hours)
                fail(first)
                site.answer = { throw siteError(ReleaseProviderProblem.UNREACHABLE) }
                next.run()
                findNext(first).shouldBeNull()
                searchDao.findResults(searchOf(first)).map { it.infoHash } shouldBe listOf(hash(2))

                // The first one is blocked by now.
                site.has(match("${MOVIE}1", 1), match("${MOVIE}9", 9))
                next.run()
                findNext(first)?.infoHash shouldBe hash(9)
                searchDao.find(searchOf(first))?.searchedAt shouldBe clock.now()
            }
        }

        test("a client that is missing is waited for") {
            SearchFixture(db).run {
                val first = start(count = 2)
                fail(first)
                tracking.deleteClient(DownloadClientId("torrents"))
                next.run()
                findNext(first).shouldBeNull()
                searchDao.findResults(searchOf(first)).size shouldBe 1
                tracking.addClient(DownloadClientType.QBITTORRENT)
                next.run()
                findNext(first)?.infoHash shouldBe hash(2)
            }
        }

        test("a release that the client can't use is left out") {
            SearchFixture(db).run {
                val site = FakeSite("site")
                val first = start(count = 3, site = site)
                site.load = { if (it.infoHash == hash(2)) DownloadSource.ofMagnetLink("https://site.test") else magnet(it.infoHash!!) }
                fail(first)
                next.run()
                findNext(first)?.infoHash shouldBe hash(3)
            }
        }

        test("a release that is loading already without the title doesn't stop the search for one") {
            SearchFixture(db).run {
                val first = start()
                tracking.queue.add(magnet(hash(2)), null, target = null, tracking.everybody)
                fail(first)
                next.run()
                findNext(first)?.infoHash shouldBe hash(3)
            }
        }

        test("nothing is downloaded that isn't needed anymore") {
            SearchFixture(db).run {
                val first = start(count = 2)
                val search = searchOf(first)
                fail(first)
                // A file that somebody added is never replaced on its own.
                tracking.library.addFile(MetadataId("movie"))
                next.run()
                findNext(first).shouldBeNull()
                searchDao.find(search).shouldBeNull()
            }
        }

        test("the version is gone") {
            SearchFixture(db).run {
                val first = start(count = 2)
                fail(first)
                tracking.wantedDao.delete(MetadataId("movie"))
                next.run()
                findNext(first).shouldBeNull()
            }
        }

        test("a private torrent without sources stays while another release takes its place") {
            SearchFixture(db).run {
                val first = start(count = 2)
                tracking.dao.update(first) { it.copy(isSuperseded = true, isPrivate = true) }
                next.run()
                findNext(first)?.infoHash shouldBe hash(2)
                tracking.row(first).run {
                    state.isFinal.shouldBeFalse()
                    clientRemoval.shouldBeNull()
                }
            }
        }

        test("a season only loads the episodes that failed") {
            SearchFixture(db).run {
                this.setUp()
                addShow()
                sites.add(FakeSite("site")).has(
                    match("Dark.Harbor.S01E01.1080p.WEB-DL.x264-GROUP", 1),
                    match("Dark.Harbor.S01.1080p.WEB-DL.x264-GROUP", 2),
                )
                val first = download(SearchReleasesBody(targetOf("show-s1e1")), "Dark.Harbor.S01E01.1080p.WEB-DL.x264-GROUP")
                fail(first)
                next.run()
                val second = findNext(first).shouldNotBeNull()
                second.infoHash shouldBe hash(2)
                tracking.dao.findItems(second.id).map { it.metadataId.value } shouldContainExactly listOf("show-s1e1")
            }
        }

        for (isBlocked in listOf(false, true)) {
            test("removing a failed download ends the attempts, also while a site can't answer, blocked: $isBlocked") {
                SearchFixture(db).run {
                    val site = FakeSite("site")
                    val first = start(site = site)
                    site.load = { throw siteError(ReleaseProviderProblem.UNREACHABLE) }
                    fail(first)
                    next.run()
                    tracking.queue.remove(first, withFiles = true, isBlocked = isBlocked, tracking.everybody)
                    site.load = { magnet(it.infoHash!!) }
                    clock.advance(1.hours)
                    next.run()
                    findNext(first).shouldBeNull()
                }
            }
        }

        for (isCancelled in listOf(true, false)) {
            test("a download that ${if (isCancelled) "is cancelled" else "goes on"} while the next release loads isn't replaced") {
                SearchFixture(db).run {
                    val site = FakeSite("site")
                    val first = start(site = site)
                    tracking.dao.update(first) { it.copy(isSuperseded = true) }
                    site.load = { release ->
                        if (isCancelled) {
                            tracking.queue.remove(first, withFiles = true, isBlocked = false, tracking.everybody)
                        } else {
                            tracking.dao.update(first) { it.copy(isSuperseded = false) }
                        }
                        magnet(release.infoHash!!)
                    }
                    next.run()
                    findNext(first).shouldBeNull()
                    // The second one isn't even loaded.
                    site.opened.size shouldBe 2
                }
            }
        }

        test("nothing else is loaded once a person has chosen another release") {
            SearchFixture(db).run {
                val site = FakeSite("site")
                val first = start(site = site)
                site.load = { throw siteError(ReleaseProviderProblem.UNREACHABLE) }
                fail(first)
                next.run()
                site.load = { magnet(it.infoHash!!) }
                val chosen = download(MOVIE_SEARCH, "${MOVIE}3")
                fail(chosen, AcquisitionReason.CLIENT_ERROR)
                clock.advance(1.hours)
                next.run()
                findNext(first).shouldBeNull()
                findNext(chosen).shouldBeNull()
            }
        }

        test("only the episodes that nothing has come for count") {
            SearchFixture(db).run {
                this.setUp()
                addShow()
                val packs = (1..2).map { match("Dark.Harbor.S01.1080p.WEB-DL.x264-GROUP$it", it) { seeders = 100 - it } }
                sites.add(FakeSite("site")).has(*packs.toTypedArray())
                val first = download(SearchReleasesBody(targetOf("show-s1")), "Dark.Harbor.S01.1080p.WEB-DL.x264-GROUP1")
                tracking.row(first).presentFiles shouldBe emptyList()
                fail(first)
                tracking.library.addFile(listOf(MetadataId("show-s1e1")), MetadataId("show"))
                next.run()
                val second = findNext(first).shouldNotBeNull()
                second.infoHash shouldBe hash(2)
                tracking.dao.findItems(second.id).map { it.metadataId.value } shouldContainExactlyInAnyOrder
                    listOf("show-s1e2", "show-s1e3")
            }
        }

        test("the attempts end when failed downloads fill the client") {
            SearchFixture(db).run {
                var last = start(count = 5)
                repeat(2) {
                    fail(last)
                    tracking.dao.update(last) { it.copy(keptReason = AcquisitionKeptReason.PRIVATE_TRACKER) }
                    next.run()
                    last = findNext(last)?.id ?: last
                }
                tracking.row(last).infoHash shouldBe hash(2)
                val shown = tracking.queue.findAll(ContentAccess.All).acquisitions
                shown.map { it.keptReason } shouldContainExactly List(2) { AcquisitionKeptReason.PRIVATE_TRACKER }
                shown.map { it.otherRelease } shouldContainExactlyInAnyOrder listOf(null, OtherReleaseState.NOT_FOUND)
            }
        }

        for (isPrivate in listOf(false, true)) {
            test("after a refused ${if (isPrivate) "private" else "public"} torrent that isn't seeded") {
                SearchFixture(db).run {
                    val first = start(count = 4)
                    tracking.addClient(DownloadClientType.QBITTORRENT) { it.copy(seeds = false) }
                    var last = first
                    // Two private ones stay, and would fill the disk from then on.
                    val attempts = if (isPrivate) 2 else 3
                    repeat(attempts) {
                        tracking.poll()
                        val torrent = tracking.torrent(checkNotNull(tracking.row(last).infoHash))
                        torrent.isPrivate = isPrivate
                        torrent.findMetadata(MOVIE, FakeTorrentFile("$MOVIE/setup.exe", 5 * MB))
                        tracking.poll()
                        tracking.row(last).reason shouldBe AcquisitionReason.DANGEROUS_FILE
                        repeat(2) { tracking.poll() }
                        next.run()
                        last = findNext(last)?.id ?: last
                    }
                    val hashes = tracking.torrents.torrents.map { it.hash }
                    if (isPrivate) {
                        hashes shouldContainExactlyInAnyOrder listOf(hash(1), hash(2))
                        findNext(last).shouldBeNull()
                    } else {
                        hashes.shouldBeEmpty()
                        tracking.row(last).infoHash shouldBe hash(4)
                    }
                }
            }
        }

        for (isPrivate in listOf(false, true)) {
            test("a third one waits until the second is ${if (isPrivate) "kept" else "gone"}") {
                SearchFixture(db).run {
                    val scope = CoroutineScope(SupervisorJob())
                    val first = start(count = 4)
                    tracking.addClient(DownloadClientType.QBITTORRENT) { it.copy(seeds = false) }

                    suspend fun refuse(
                        id: AcquisitionId,
                        isPrivate: Boolean,
                    ) {
                        tracking.poll()
                        val torrent = tracking.torrent(checkNotNull(tracking.row(id).infoHash))
                        torrent.isPrivate = isPrivate
                        torrent.findMetadata(MOVIE, FakeTorrentFile("$MOVIE/setup.exe", 5 * MB))
                        tracking.poll()
                    }
                    refuse(first, isPrivate = true)
                    next.run()
                    val second = checkNotNull(findNext(first)).id
                    refuse(second, isPrivate = false)
                    next.run()
                    findNext(second).shouldBeNull()

                    tracking.torrent(hash(2)).isPrivate = isPrivate
                    val ended = scope.async(start = CoroutineStart.UNDISPATCHED) {
                        tracking.states.changes.first {
                            it.acquisition.id ==
                                second
                        }
                    }
                    tracking.poll()
                    // Nobody has to wait for the next round.
                    withTimeout(5.seconds) { ended.await() }.acquisition.clientRemoval.shouldBeNull()
                    next.run()
                    findNext(second)?.infoHash shouldBe hash(3).takeUnless { isPrivate }
                }
            }
        }

        test("people see that another release is looked for, and when there is none") {
            SearchFixture(db).run {
                val site = FakeSite("site")
                val first = start(count = 2, site = site)
                val movie = MetadataId("movie")

                suspend fun shown() =
                    tracking.queue
                        .findForTitles(listOf(movie), ContentAccess.All, canManage = true)
                        .values
                        .map { it.state to it.otherRelease }

                shown() shouldBe listOf(AcquisitionState.SENDING to null)
                site.load = { throw siteError(ReleaseProviderProblem.UNREACHABLE) }
                fail(first)
                shown() shouldBe listOf(AcquisitionState.FAILED to OtherReleaseState.SEARCHING)
                next.run()
                clock.advance(1.hours)
                site.load = { magnet(it.infoHash!!) }
                next.run()
                shown() shouldBe listOf(AcquisitionState.SENDING to null)
                val second = findNext(first).shouldNotBeNull().id
                fail(second)
                next.run()
                shown() shouldBe listOf(AcquisitionState.FAILED to OtherReleaseState.NOT_FOUND)
                tracking.queue.remove(second, withFiles = true, isBlocked = false, tracking.everybody)
                shown().shouldBeEmpty()
            }
        }

        test("the next release of a news server") {
            SearchFixture(db).run {
                tracking.addClient(DownloadClientType.SABNZBD)
                addMovie()
                val site = sites.add(FakeSite("site", ReleaseProtocol.USENET))
                site.has(match("${MOVIE}1", id = "1") { grabs = 9 }, match("${MOVIE}2", id = "2"))
                val first = download(MOVIE_SEARCH, "${MOVIE}1")
                fail(first, AcquisitionReason.INCOMPLETE)
                next.run()
                findNext(first)?.releaseKey shouldBe "2"
            }
        }

        test("the next release of a news server after one that made no progress") {
            SearchFixture(db).run {
                tracking.addClient(DownloadClientType.SABNZBD) { it.copy(stalledLimitMinutes = 0.5) }
                addMovie()
                val site = sites.add(FakeSite("site", ReleaseProtocol.USENET))
                site.has(match("${MOVIE}1", id = "1") { grabs = 9 }, match("${MOVIE}2", id = "2"))
                val first = download(MOVIE_SEARCH, "${MOVIE}1")
                repeat(3) { tracking.poll() }
                next.run()
                findNext(first).shouldBeNull()
                repeat(8) { tracking.poll() }
                tracking.row(first).reason shouldBe AcquisitionReason.STALLED
                next.run()
                findNext(first)?.releaseKey shouldBe "2"
            }
        }
    })

/** The rounds and the test write at the same time. */
class NextReleaseRoundsTest :
    FunSpec({
        val db by bindPooledTestDatabase()

        test("it follows the changes of the downloads") {
            SearchFixture(db).run {
                val first = start()
                val scope = CoroutineScope(SupervisorJob())
                try {
                    next.start(scope)
                    clock.advance(1.minutes)
                    fail(first)
                    eventually(10.seconds) { findNext(first)?.infoHash shouldBe hash(2) }
                } finally {
                    scope.cancel()
                }
            }
        }

        context("after a download that nobody has asked for") {
            suspend fun SearchFixture.startAutomatic(site: FakeSite = FakeSite("site")): AcquisitionId {
                setUp()
                tracking.addWantedMovie()
                sites.add(site).has(*matches(3).toTypedArray())
                val releases = searchAll(ReleaseSearchRequest(targetOf("movie"), chosenBy = ChosenBy.SERVER)).releases
                val request = StartRequest(
                    release = releases.first(),
                    others = releases.drop(1),
                    target = targetOf("movie"),
                    chosenBy = ChosenBy.SERVER,
                    start = AcquisitionStart.PLANNED_SEARCH,
                    userId = null,
                    storedSearchId = null,
                    searchedAt = clock.now(),
                )
                return starter.start(request).shouldBeInstanceOf<StartResult.Started>().id
            }

            test("the next one isn't asked for by anybody either") {
                SearchFixture(db).run {
                    val first = startAutomatic()
                    fail(first)
                    next.run()
                    val second = findNext(first).shouldNotBeNull()
                    second.infoHash shouldBe hash(2)
                    second.chosenBy shouldBe ChosenBy.SERVER
                }
            }

            test("nothing is searched again, and people aren't told") {
                SearchFixture(db).run {
                    val site = FakeSite("site")
                    val first = startAutomatic(site)
                    val search = tracking.row(first).searchId.shouldNotBeNull()
                    val count = site.queries.size
                    clock.advance(25.hours)
                    fail(first)
                    next.run()
                    site.queries.size shouldBe count
                    findNext(first).shouldBeNull()
                    searchDao.find(search).shouldBeNull()
                }
            }

            for (obstacle in listOf(StartObstacle.OFF, StartObstacle.SUGGESTS_ONLY, StartObstacle.NOT_MONITORED)) {
                test("nothing else is tried with $obstacle") {
                    SearchFixture(db).run {
                        val first = startAutomatic()
                        val search = tracking.row(first).searchId.shouldNotBeNull()
                        fail(first)
                        gate.obstacle = obstacle
                        next.run()
                        findNext(first).shouldBeNull()
                        searchDao.find(search).shouldBeNull()
                    }
                }
            }

            test("a pause is waited for") {
                SearchFixture(db).run {
                    val site = FakeSite("site")
                    val first = startAutomatic(site)
                    fail(first)
                    gate.obstacle = StartObstacle.PAUSED
                    next.run()
                    findNext(first).shouldBeNull()
                    site.opened.size shouldBe 1
                    gate.obstacle = null
                    next.run()
                    findNext(first)?.infoHash shouldBe hash(2)
                }
            }
        }
    })
