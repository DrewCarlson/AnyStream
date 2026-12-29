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
package anystream.acquisition.automation

import anystream.acquisition.provider.ReleaseProviderProblem
import anystream.acquisition.search.siteError
import anystream.db.DeleteUserResult
import anystream.db.MonitoringChange
import anystream.db.MonitoringChoiceDao
import anystream.db.UserDao
import anystream.db.activeGrant
import anystream.db.bindTestDatabase
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionStart
import anystream.models.AcquisitionState
import anystream.models.AutomationMode
import anystream.models.MediaKind
import anystream.models.MediaRequestRow
import anystream.models.MetadataId
import anystream.models.MonitoredSeasonRow
import anystream.models.RequestIssue
import anystream.models.RequestProblem
import anystream.models.RequestState
import anystream.models.StartObstacle
import anystream.models.SuggestReason
import anystream.models.WantedFileState
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

private const val OTHER_1080 = "Quiet.River.2026.1080p.WEB-DL.x264-OTHER"

class RequestedDownloadsTest :
    FunSpec({
        val db by bindTestDatabase()

        suspend fun fixture(mode: AutomationMode = AutomationMode.ON) = AutomationFixture(db).setUp(mode)

        suspend fun AutomationFixture.itemOf(request: MediaRequestRow) = item(requests.version(request))

        /** Nothing starts, now and later, and also after the server was started again. */
        suspend fun AutomationFixture.checkNothingStarts(count: Int = 0) {
            advance(3.days)
            restart()
            advance(3.days)
            findDownloads() shouldHaveSize count
        }

        for (mode in AutomationMode.entries) {
            test("a requested movie is downloaded at once with the mode $mode, and never replaced") {
                fixture(mode).run {
                    val site = addSite()
                    site.publish(RIVER_720, 1, now - 90.days)
                    site.publish(RIVER_1080, 2, now + 2.days)
                    addTitle(availableAt = now - 200.days)
                    val request = requests.askAndApprove(RIVER)
                    request.state shouldBe RequestState.STARTING
                    onDownload = { importMovie(it) }
                    advance(10.minutes)
                    findDownloads().single().run {
                        releaseTitle shouldBe RIVER_720
                        startedBy shouldBe AcquisitionStart.REQUEST
                        userId.shouldBeNull()
                    }
                    advance(20.days)
                    findDownloaded() shouldBe listOf(RIVER_720)
                    requests.version(request).isMonitored shouldBe false
                    itemOf(request).run {
                        requestGrantedAt.shouldBeNull()
                        fileState shouldBe WantedFileState.BELOW_TARGET
                    }
                    site.findRequests(SiteRequestKind.OPEN) shouldHaveSize 1
                }
            }
        }

        for (mode in listOf(AutomationMode.SUGGEST, AutomationMode.OFF)) {
            test("only what was requested is downloaded with the mode $mode") {
                fixture(mode).run {
                    val site = addSite("site-$mode")
                    val monitored = addMovie("other-$mode", "Other $mode")
                    site.publish("Other.$mode.2026.1080p.WEB-DL.x264-GROUP", 1)
                    site.publish("Asked.$mode.2026.1080p.WEB-DL.x264-GROUP", 2, now + 2.days)
                    addTitle("asked-$mode", "Asked $mode")
                    val request = requests.askAndApprove("asked-$mode")
                    advance(5.days)
                    findDownloads().map { it.metadataId } shouldBe listOf(MetadataId("asked-$mode"))
                    automation.findObstacle(monitored, item(monitored)) shouldBe
                        if (mode == AutomationMode.OFF) StartObstacle.OFF else StartObstacle.SUGGESTS_ONLY
                    if (mode == AutomationMode.OFF) {
                        item(monitored).lastSearchAt.shouldBeNull()
                        findStored(monitored).shouldBeNull()
                        site.requests.none { "other" in it.text } shouldBe true
                    } else {
                        findStored(monitored).shouldNotBeNull()
                    }
                    requests.version(request).isMonitored shouldBe false
                }
            }
        }

        test("no site is asked while everything is off and nobody has said yes") {
            fixture(AutomationMode.OFF).run {
                val site = addSite()
                site.publish(RIVER_1080, 1)
                addMovie("other", "Other Movie")
                addTitle()
                requests.ask(RIVER)
                advance(3.days)
                automation.findGeneralObstacle() shouldBe StartObstacle.OFF
                site.requests.shouldBeEmpty()
                findDownloads().shouldBeEmpty()
            }
        }

        test("what waits for a client starts soon after it answers again, without another search") {
            fixture(AutomationMode.OFF).run {
                val site = addSite(hasLatest = false)
                site.publish(RIVER_1080, 1)
                addTitle()
                tracking.torrents.isUnreachable = true
                requests.askAndApprove(RIVER)
                advance(23.minutes)
                findDownloads().shouldBeEmpty()
                val searches = site.findRequests(SiteRequestKind.SEARCH)
                searches.shouldNotBeEmpty()
                tracking.torrents.isUnreachable = false
                val backAt = now
                advance(5.minutes)
                findDownloads().single().createdAt shouldBeLessThanOrEqualTo backAt + 1.minutes
                site.findRequests(SiteRequestKind.SEARCH) shouldBe searches
            }
        }

        test("a movie that isn't out yet is downloaded on its day") {
            fixture(AutomationMode.OFF).run {
                val site = addSite(hasLatest = false)
                val availableAt = START_OF_DAY + 10.days
                addTitle(availableAt = availableAt)
                site.publish(RIVER_1080, 1, availableAt - 14.hours)
                val request = requests.askAndApprove(RIVER)
                advance(8.days)
                site.requests.shouldBeEmpty()
                advance(4.days)
                val download = findDownloads().single()
                download.createdAt shouldBe itemOf(request).availableAt
                download.startedBy shouldBe AcquisitionStart.REQUEST
            }
        }

        test("what isn't found is searched again by the plan of a new title") {
            fixture(AutomationMode.OFF).run {
                val site = addSite(hasLatest = false)
                addTitle()
                val request = requests.askAndApprove(RIVER)
                val grantedAt = request.grantedAt.shouldNotBeNull()
                advance(8.days)
                site.findRequests(SiteRequestKind.SEARCH).distinct().map { it - grantedAt } shouldBe
                    listOf(0.hours, 6.hours, 1.days, 3.days, 7.days)
                requests.request(request.id!!).state shouldBe RequestState.STARTING
            }
        }

        test("a requested movie doesn't wait for the old ones of this hour") {
            fixture(AutomationMode.SUGGEST).run {
                val site = addSite(hasLatest = false)
                repeat(6) { number ->
                    site.publish("Old.Movie.$number.2025.1080p.WEB-DL.x264-GROUP", number + 1, now - 200.days)
                    addMovie("old$number", "Old Movie $number", availableAt = START_OF_DAY - 400.days)
                }
                automation.setMode(AutomationMode.ON, includesMissing = true)
                advance(30.minutes)
                findDownloads() shouldHaveSize 2
                site.publish("Asked.Movie.2025.1080p.WEB-DL.x264-GROUP", 100, now - 200.days)
                addTitle("asked", "Asked Movie", availableAt = START_OF_DAY - 400.days)
                requests.askAndApprove("asked")
                work()
                findDownloads().map { it.startedBy } shouldBe
                    listOf(AcquisitionStart.PLANNED_SEARCH, AcquisitionStart.PLANNED_SEARCH, AcquisitionStart.REQUEST)
            }
        }

        for (kind in listOf(SiteRequestKind.SEARCH, SiteRequestKind.OPEN)) {
            test("nothing starts that is denied while a site answers a request to $kind") {
                fixture().run {
                    val site = addSite(hasLatest = false)
                    site.publish(RIVER_1080, 1)
                    addTitle()
                    val request = requests.askAndApprove(RIVER)
                    site.beforeAnswer = { if (it.kind == kind) requests.deny(request.id!!) }
                    work()
                    site.findRequests(kind) shouldHaveSize 1
                    requests.request(request.id!!).state shouldBe RequestState.DENIED
                    checkNothingStarts()
                    itemOf(request).run {
                        requestGrantedAt.shouldBeNull()
                        nextSearchAt.shouldBeNull()
                    }
                }
            }
        }

        for (isWhileLoading in listOf(false, true)) {
            test("no other release is tried once a request is denied, while it's loaded from its site: $isWhileLoading") {
                fixture().run {
                    val id = "movie-$isWhileLoading"
                    val site = addSite("site-$isWhileLoading")
                    site.publish("Movie.$isWhileLoading.2026.1080p.WEB-DL.x264-GROUP", 1)
                    site.publish("Movie.$isWhileLoading.2026.1080p.WEB-DL.x264-OTHER", 2)
                    addTitle(id, "Movie $isWhileLoading")
                    val before = findDownloads().size
                    val request = requests.askAndApprove(id)
                    while (planner.run()) onStep()
                    val download = findDownloads().last()
                    download.metadataId shouldBe MetadataId(id)
                    fail(download, AcquisitionReason.WRONG_QUALITY)
                    if (isWhileLoading) {
                        site.beforeAnswer = { if (it.kind == SiteRequestKind.OPEN) requests.deny(request.id!!) }
                        next.run()
                        site.findRequests(SiteRequestKind.OPEN) shouldHaveSize 2
                    } else {
                        requests.deny(request.id!!).failures.size shouldBe 0
                    }
                    requests.request(request.id!!).state shouldBe RequestState.DENIED
                    checkNothingStarts(before + 1)
                }
            }
        }

        test("the next release is tried as long as somebody waits for it") {
            fixture(AutomationMode.OFF).run {
                val site = addSite()
                site.publish(RIVER_1080, 1)
                site.publish(OTHER_1080, 2)
                addTitle()
                requests.askAndApprove(RIVER)
                var failures = 0
                onDownload = { if (failures++ == 0) fail(it, AcquisitionReason.WRONG_QUALITY) else importMovie(it) }
                advance(1.days)
                findDownloads().map { it.state } shouldBe listOf(AcquisitionState.FAILED, AcquisitionState.FINISHED)
                findDownloads().last().startedBy shouldBe AcquisitionStart.NEXT_RELEASE
            }
        }

        test("nothing is denied once a download has started") {
            fixture().run {
                addSite().publish(RIVER_1080, 1)
                addTitle()
                val id = requests.askAndApprove(RIVER).id!!
                work()
                requests.deny(id).failures shouldBe mapOf(id to RequestProblem.DOWNLOAD_STARTED)
                requests.request(id).state shouldBe RequestState.STARTING
            }
        }

        test("a pause and the stop after too many failures also count for requests") {
            fixture(AutomationMode.OFF).run {
                val site = addSite()
                site.publish(RIVER_1080, 1)
                addTitle()
                automation.pause(resumeAt = null, userId = null)
                requests.askAndApprove(RIVER)
                advance(2.days)
                site.requests.shouldBeEmpty()
                automation.findGeneralObstacle() shouldBe StartObstacle.PAUSED
                automation.resume()
                stateDao.stop(now)
                advance(2.days)
                site.requests.shouldBeEmpty()
                clock.advance(1.minutes)
                automation.resume()
                advance(1.hours)
                findDownloads() shouldHaveSize 1
            }
        }

        for (steps in 0..3) {
            test("the server can stop after $steps steps") {
                fixture().run {
                    val id = "movie$steps"
                    addSite("site$steps").publish("Movie.$steps.2026.1080p.WEB-DL.x264-GROUP", steps + 1)
                    addTitle(id, "Movie $steps")
                    val request = requests.ask(id)
                    requests.decide(request.id!!)
                    if (steps > 0) requests.prepare(request.id!!)
                    if (steps > 1) requests.dao.grant(request.id!!, requests.request(request.id!!).grantedAt!!, emptySet(), now)
                    if (steps > 2) requests.start(request.id!!)
                    restart()
                    // The administrator says yes again, which changes nothing.
                    requests.approve(request.id!!)
                    onDownload = { importMovie(it) }
                    advance(2.days)
                    withClue("After $steps steps") {
                        findDownloads().filter { it.metadataId == MetadataId(id) } shouldHaveSize 1
                    }
                }
            }
        }

        test("a stored release isn't used after a restart when the request was denied meanwhile") {
            fixture().run {
                val site = addSite()
                site.publish(RIVER_1080, 1)
                addTitle()
                val request = requests.askAndApprove(RIVER)
                // Found, but the site can't give it away.
                site.beforeAnswer = {
                    if (it.kind == SiteRequestKind.OPEN) {
                        throw siteError(ReleaseProviderProblem.UNREACHABLE)
                    }
                }
                work()
                findStored(requests.version(request)).shouldNotBeNull()
                site.beforeAnswer = {}
                requests.deny(request.id!!)
                restart()
                checkNothingStarts()
            }
        }

        test("a file is never replaced for a request, whatever the server knows about it") {
            fixture().run {
                val site = addSite()
                addTitle()
                val request = requests.askAndApprove(RIVER)
                // Nobody has told the server about the file yet.
                tracking.writeLibraryFile("a video", tracking.fs.getPath("/movie/$RIVER.mkv"))
                tracking.registerFile("/movie/$RIVER.mkv", MetadataId(RIVER))
                itemOf(request).requestGrantedAt.shouldNotBeNull()
                site.publish(RIVER_1080, 1)
                while (planner.run()) onStep()
                feeds.run()
                site.requests.shouldNotBeEmpty()
                findDownloads().shouldBeEmpty()
                checkNothingStarts()
            }
        }

        test("a file of the version isn't replaced by a better one while its item is out of date") {
            fixture(AutomationMode.OFF).run {
                val site = addSite()
                addTitle()
                val request = requests.askAndApprove(RIVER)
                val version = requests.version(request)
                val before = itemOf(request)
                addForeignFile(version, RIVER_720)
                itemDao.update(version.id, before.metadataId) { before }
                itemOf(request) shouldBe before
                site.publish(RIVER_1080, 1)
                feeds.run()
                while (planner.run()) onStep()
                site.requests.shouldNotBeEmpty()
                checkNothingStarts()
                itemOf(request).fileState shouldBe WantedFileState.BELOW_TARGET
            }
        }

        test("a file on a disk that is away isn't downloaded again") {
            fixture().run {
                addSite().publish(RIVER_1080, 1)
                addTitle()
                tracking.writeLibraryFile("a video", tracking.fs.getPath("/movie/$RIVER.mkv"))
                tracking.registerFile("/movie/$RIVER.mkv", MetadataId(RIVER))
                tracking.files.isConnected = false
                requests.askAndApprove(RIVER)
                checkNothingStarts()
            }
        }

        test("a cancelled download doesn't come back by itself") {
            fixture().run {
                addSite().publish(RIVER_1080, 1)
                addTitle()
                val request = requests.askAndApprove(RIVER)
                val version = requests.version(request)
                itemDao.update(version.id, MetadataId(RIVER)) { it.copy(suggestsBecause = SuggestReason.CANCELLED) }
                checkNothingStarts()
                itemOf(request).suggestsBecause shouldBe SuggestReason.CANCELLED
                // Not even when somebody else asks and nobody has to approve it.
                requests.start(requests.ask(RIVER, user = "other", isAutomatic = true).id!!)
                checkNothingStarts()
                itemOf(request).suggestsBecause shouldBe SuggestReason.CANCELLED
            }
        }

        test("nothing more starts once an administrator turns the version off") {
            fixture().run {
                val site = addSite()
                addTitle()
                val request = requests.askAndApprove(RIVER)
                advance(1.hours)
                tracking.wantedDao.setMonitored(listOf(requests.version(request).id), isMonitored = false, now = now)
                site.publish(RIVER_1080, 1)
                checkNothingStarts()
                requests.request(request.id!!).grantedAt.shouldBeNull()
            }
        }

        test("a title that is monitored stays that when its request is denied") {
            fixture().run {
                val site = addSite()
                val version = addMovie()
                advance(1.hours)
                val request = requests.askAndApprove(RIVER)
                requests.version(request).id shouldBe version.id
                requests.deny(request.id!!)
                requests.version(request) shouldBe tracking.wantedDao.findVersion(version.id)
                requests.version(request).isMonitored shouldBe true
                site.publish(RIVER_1080, 1, now + 1.hours)
                advance(3.days)
                findDownloads().single().startedBy shouldBe AcquisitionStart.FEED
            }
        }

        test("two users who ask for the same get one download, and the second one keeps it when the first is denied") {
            fixture().run {
                val site = addSite()
                addTitle()
                val first = requests.askAndApprove(RIVER, user = "first")
                val second = requests.askAndApprove(RIVER, user = "second")
                requests.version(first).id shouldBe requests.version(second).id
                requests.deny(first.id!!)
                site.publish(RIVER_1080, 1)
                onDownload = { importMovie(it) }
                advance(5.days)
                findDownloaded() shouldBe listOf(RIVER_1080)
            }
        }

        test("nothing starts for a deleted account") {
            fixture().run {
                val site = addSite()
                addTitle()
                val request = requests.askAndApprove(RIVER)
                val version = requests.version(request)
                itemOf(request).requestGrantedAt.shouldNotBeNull()
                UserDao(db).deleteUser(requests.user("user")) shouldBe DeleteUserResult.DELETED
                itemDao
                    .findByVersions(listOf(version.id))
                    .single()
                    .requestGrantedAt
                    .shouldBeNull()
                site.publish(RIVER_1080, 1)
                checkNothingStarts()
            }
        }

        test("nothing starts for a user who was turned off, until they're back") {
            fixture(AutomationMode.OFF).run {
                val site = addSite()
                addTitle()
                val request = requests.askAndApprove(RIVER)
                requests.turnOff("user")
                site.publish(RIVER_1080, 1)
                advance(2.days)
                findDownloads().shouldBeEmpty()
                requests.request(request.id!!).run {
                    grantedAt.shouldNotBeNull()
                    activeGrant.shouldBeNull()
                }
                itemOf(request).requestGrantedAt.shouldBeNull()

                requests.turnOff("user", isDisabled = false)
                requests.start(request.id!!)
                advance(2.days)
                findDownloads() shouldHaveSize 1
            }
        }

        test("what was searched before is searched at once when the user is back, unless it isn't out yet") {
            fixture(AutomationMode.OFF).run {
                val site = addSite(hasLatest = false)
                addTitle()
                addTitle("later", "Later Movie", availableAt = now + 30.days)
                val request = requests.askAndApprove(RIVER)
                val later = requests.askAndApprove("later")
                advance(8.days)
                requests.turnOff("user")
                listOf(request, later).forEach { requests.downloads.suspend(setOf(it.id!!)) }
                site.publish(RIVER_1080, 1)
                advance(1.hours)
                itemOf(request).nextSearchAt.shouldBeNull()

                requests.turnOff("user", isDisabled = false)
                val backAt = now
                listOf(request, later).forEach { requests.start(it.id!!) }
                itemOf(later).nextSearchAt.shouldNotBeNull() shouldBe itemOf(later).availableAt
                advance(10.minutes)
                findDownloads().single().createdAt shouldBeLessThanOrEqualTo backAt + 5.minutes
            }
        }

        test("the quality can only be chosen while nothing depends on it") {
            fixture(AutomationMode.OFF).run {
                addTitle()
                val first = requests.ask(RIVER)
                requests.prepare(first.id!!)
                val version = requests.version(first)
                requests.downloads.canChooseQuality(version.id) shouldBe true
                requests.approve(first.id!!)
                requests.downloads.canChooseQuality(version.id) shouldBe false
                requests.deny(first.id!!)
                requests.downloads.canChooseQuality(version.id) shouldBe true
                requests.downloads.canChooseQuality(addMovie("other", "Other Movie").id) shouldBe false
                // What a title has already stays.
                val other = requests.ask("other")
                requests.prepare(other.id!!)
                requests.version(other).isMonitored shouldBe true
            }
        }

        test("the end of a search is told, also when nothing was found") {
            fixture(AutomationMode.OFF).run {
                addSite(hasLatest = false)
                addTitle()
                requests.askAndApprove(RIVER)
                coroutineScope {
                    val searched = async(start = CoroutineStart.UNDISPATCHED) { planner.searched.first() }
                    work()
                    searched.await() shouldBe MetadataId(RIVER)
                }
            }
        }

        context("a movie that was deleted") {
            /** @param isWanted whether the server has looked for it before. */
            suspend fun AutomationFixture.addDeleted(isWanted: Boolean) {
                if (isWanted) addMovie { it.copy(isMonitored = false, monitoredAt = null) } else addTitle()
                tracking.writeLibraryFile("a video", tracking.fs.getPath("/movie/$RIVER.mkv"))
                tracking.registerFile("/movie/$RIVER.mkv", MetadataId(RIVER))
                items.refresh(listOf(MetadataId(RIVER)))
                deleteMovie()
            }

            for (isWanted in listOf(true, false)) {
                test("waits for a person when the server says yes by itself, wanted before: $isWanted") {
                    fixture().run {
                        val site = addSite()
                        site.publish(RIVER_1080, 1)
                        addDeleted(isWanted)
                        val id = requests.ask(RIVER, isAutomatic = true).id!!
                        requests.start(id).run {
                            state shouldBe RequestState.OPEN
                            issue shouldBe RequestIssue.WAS_DELETED
                            grantedAt.shouldBeNull()
                        }
                        checkNothingStarts()
                        automation.setMode(AutomationMode.OFF, includesMissing = false)
                        automation.setMode(AutomationMode.ON, includesMissing = true)
                        requests.start(id).state shouldBe RequestState.OPEN
                        checkNothingStarts()
                        site.findRequests(SiteRequestKind.SEARCH).shouldBeEmpty()

                        requests.approve(id).state shouldBe RequestState.STARTING
                        onDownload = { importMovie(it) }
                        advance(1.days)
                        findDownloaded() shouldBe listOf(RIVER_1080)
                    }
                }
            }

            test("is gone again when a person has said yes and then no") {
                fixture().run {
                    val site = addSite()
                    addDeleted(isWanted = true)
                    val request = requests.askAndApprove(RIVER)
                    itemOf(request).fileState shouldBe WantedFileState.NONE
                    advance(1.days)
                    requests.deny(request.id!!)
                    itemOf(request).fileState shouldBe WantedFileState.GONE
                    site.publish(RIVER_1080, 1)
                    checkNothingStarts()
                }
            }

            for (kind in listOf(null, SiteRequestKind.SEARCH, SiteRequestKind.OPEN)) {
                test("while the server looks for it isn't downloaded, during ${kind ?: "the wait"}") {
                    fixture().run {
                        val site = addSite()
                        addTitle()
                        val request = requests.ask(RIVER, isAutomatic = true)
                        requests.start(request.id!!).state shouldBe RequestState.STARTING

                        suspend fun delete() {
                            // Neither the scan nor the server has looked at the title again.
                            tracking.writeLibraryFile("a video", tracking.fs.getPath("/movie/$RIVER.mkv"))
                            tracking.registerFile("/movie/$RIVER.mkv", MetadataId(RIVER))
                            deleteMovie(isNoticed = false)
                        }
                        if (kind == null) delete()
                        site.publish(RIVER_1080, 1)
                        var isDeleted = false
                        site.beforeAnswer = {
                            if (it.kind == kind && !isDeleted) {
                                isDeleted = true
                                delete()
                            }
                        }
                        while (planner.run()) onStep()
                        findDownloads().shouldBeEmpty()
                        checkNothingStarts()
                        requests.request(request.id!!).run {
                            state shouldBe RequestState.OPEN
                            issue shouldBe RequestIssue.WAS_DELETED
                        }
                    }
                }
            }

            test("while its release failed isn't tried with another one") {
                fixture().run {
                    val site = addSite()
                    site.publish(RIVER_1080, 1)
                    site.publish(OTHER_1080, 2)
                    addTitle()
                    requests.start(requests.ask(RIVER, isAutomatic = true).id!!)
                    while (planner.run()) onStep()
                    fail(findDownloads().single(), AcquisitionReason.WRONG_QUALITY)
                    tracking.writeLibraryFile("a video", tracking.fs.getPath("/movie/$RIVER.mkv"))
                    tracking.registerFile("/movie/$RIVER.mkv", MetadataId(RIVER))
                    deleteMovie(isNoticed = false)
                    next.run()
                    checkNothingStarts(1)
                }
            }

            test("comes back while it's looked for when a person has said yes") {
                fixture().run {
                    val site = addSite()
                    addDeleted(isWanted = false)
                    requests.askAndApprove(RIVER)
                    advance(2.days)
                    site.publish(RIVER_1080, 1)
                    restart()
                    advance(2.days)
                    findDownloaded() shouldBe listOf(RIVER_1080)
                }
            }
        }

        context("shows") {
            fun simulation() = ShowSimulation(db)

            suspend fun ShowSimulation.versionOf(request: MediaRequestRow) = base.requests.version(request)

            suspend fun ShowSimulation.publishSeason(
                site: TimelineSite,
                name: String,
                season: Int,
                count: Int,
            ) = repeat(count) { index ->
                val episode = "S0${season}E${"${index + 1}".padStart(2, '0')}"
                site.run { publishShow("$name.$episode.1080p.WEB-DL.x264-GROUP", now - 100.days) }
            }

            suspend fun ShowSimulation.approve(
                season: Int? = null,
                user: String = "user",
            ) = base.requests.askAndApprove("show", season, user, MediaKind.TV)

            val aired = List(10) { START_OF_DAY - 400.days + it.days }

            test("only the missing episodes of the season are downloaded") {
                simulation().setUp(AutomationMode.OFF).run {
                    val site = addSite()
                    addTitle("show", "Long Show", mapOf(0 to aired.take(1), 1 to aired, 2 to aired))
                    (1..2).forEach { publishSeason(site, "Long.Show", it, 10) }
                    site.publishShow("Long.Show.S00E01.1080p.WEB-DL.x264-GROUP", now - 100.days)
                    (1..6).forEach { addFileOfPerson(MetadataId("show-s1e$it")) }
                    val request = approve(season = 1)
                    live(5)
                    findDownloaded(versionOf(request)) shouldBe listOf("s1e10", "s1e7", "s1e8", "s1e9")
                }
            }

            test("all episodes, with the one that airs later and without specials") {
                simulation().setUp(AutomationMode.SUGGEST).run {
                    val site = addSite()
                    addTitle("show", "Long Show", mapOf(0 to aired.take(1), 1 to aired.take(3)))
                    publishSeason(site, "Long.Show", 1, 3)
                    site.publishShow("Long.Show.S00E01.1080p.WEB-DL.x264-GROUP", now - 100.days)
                    val request = approve()
                    live(5)
                    findDownloaded(versionOf(request)) shouldBe listOf("s1e1", "s1e2", "s1e3")
                    val airsAt = now + 20.days
                    addEpisodes(versionOf(request), Triple(2, 1, airsAt))
                    site.publishShow("Long.Show.S02E01.1080p.WEB-DL.x264-GROUP", airsAt + 10.hours)
                    live(25)
                    findDownloaded(versionOf(request)) shouldBe listOf("s1e1", "s1e2", "s1e3", "s2e1")
                    findDownloads(versionOf(request)).last().createdAt - (airsAt + 10.hours) shouldBeLessThanOrEqualTo 1.days
                }
            }

            test("nothing more of a show starts while it's paused") {
                simulation().setUp().run {
                    val site = addSite()
                    addTitle("show", "Long Show", mapOf(1 to aired))
                    publishSeason(site, "Long.Show", 1, 10)
                    loadTime = 1.days
                    val request = approve()
                    base.work()
                    val count = findDownloads(versionOf(request)).size
                    base.automation.pause(resumeAt = null, userId = null)
                    live(4)
                    findDownloads(versionOf(request)) shouldHaveSize count
                    base.automation.resume()
                    loadTime = 30.minutes
                    live(4)
                    findDownloaded(versionOf(request)) shouldHaveSize 10
                }
            }

            test("a season that somebody turns off isn't downloaded anymore") {
                simulation().setUp().run {
                    val site = addSite()
                    val showId = addTitle("show", "Long Show", mapOf(1 to aired.take(2), 2 to aired.take(2)))
                    val request = approve()
                    base.clock.advance(1.minutes)
                    val admin = base.requests.user("admin")
                    val off = MonitoredSeasonRow(showId, 2, episodeOrder = "", isMonitored = false, chosenAt = now, userId = admin)
                    MonitoringChoiceDao(db).change(showId, MonitoringChange(seasons = listOf(off)))
                    items(versionOf(request)).filterValues { it.requestGrantedAt != null }.keys shouldBe setOf("s1e1", "s1e2")
                    (1..2).forEach { publishSeason(site, "Long.Show", it, 2) }
                    live(4)
                    findDownloaded(versionOf(request)) shouldBe listOf("s1e1", "s1e2")
                }
            }

            test("a season stays requested when all episodes are denied") {
                simulation().setUp().run {
                    val site = addSite()
                    addTitle("show", "Long Show", mapOf(1 to aired.take(2), 2 to aired.take(2)))
                    val season = approve(season = 2, user = "first")
                    val all = approve(user = "second")
                    base.requests.deny(all.id!!)
                    (1..2).forEach { publishSeason(site, "Long.Show", it, 2) }
                    live(4)
                    findDownloaded(versionOf(season)) shouldBe listOf("s2e1", "s2e2")
                }
            }

            test("a monitored show keeps its choices, and gets the season that was turned off only for the request") {
                simulation().setUp().run {
                    val site = addSite()
                    val version = addShow("show", "Long Show", mapOf(1 to aired.take(2), 2 to aired.take(2)), offSeasons = setOf(2))
                    base.clock.advance(1.minutes)
                    val before = base.tracking.wantedDao.findChoices(listOf(version.metadataId))
                    val title = base.tracking.wantedDao
                        .find(version.metadataId)
                        .shouldNotBeNull()
                        .title
                    val request = approve(season = 2)
                    versionOf(request) shouldBe version
                    base.requests.deny(request.id!!)
                    items(version).filterValues { it.requestGrantedAt != null }.keys.shouldBeEmpty()
                    val again = approve(season = 2)
                    publishSeason(site, "Long.Show", 1, 2)
                    publishSeason(site, "Long.Show", 2, 2)
                    live(4)
                    // The first season was there before, and nobody wanted the old episodes.
                    findDownloaded(versionOf(again)) shouldBe listOf("s2e1", "s2e2")
                    base.tracking.wantedDao.findChoices(listOf(version.metadataId)).values.single().run {
                        seasons.map { it.season to it.isMonitored } shouldBe
                            before.values
                                .single()
                                .seasons
                                .map { it.season to it.isMonitored }
                    }
                    base.tracking.wantedDao
                        .find(version.metadataId)
                        ?.title
                        ?.rule shouldBe title.rule
                }
            }

            test("one deleted episode lets the whole request of the server wait, and an approved one goes on without it") {
                simulation().setUp().run {
                    val site = addSite()
                    addTitle("show", "Long Show", mapOf(1 to aired.take(3)))
                    addFileOfPerson(MetadataId("show-s1e2"))
                    deleteFileOfPerson(MetadataId("show-s1e2"))
                    publishSeason(site, "Long.Show", 1, 3)
                    val kind = MediaKind.TV
                    val waiting = base.requests.ask("show", kind = kind, isAutomatic = true)
                    base.requests.start(waiting.id!!).issue shouldBe RequestIssue.WAS_DELETED
                    live(3)
                    base.findDownloads().shouldBeEmpty()

                    addTitle("later", "Later Show", mapOf(1 to aired.take(3)))
                    val automatic = base.requests.ask("later", kind = kind, isAutomatic = true)
                    base.requests.start(automatic.id!!).state shouldBe RequestState.STARTING
                    site.publishShow("Later.Show.S01E01.1080p.WEB-DL.x264-GROUP")
                    live(1)
                    base.requests.request(automatic.id!!).state shouldBe RequestState.AVAILABLE
                    addFileOfPerson(MetadataId("later-s1e2"))
                    deleteFileOfPerson(MetadataId("later-s1e2"))
                    (2..3).forEach { site.publishShow("Later.Show.S01E0$it.1080p.WEB-DL.x264-GROUP") }
                    live(3)
                    findDownloaded(versionOf(automatic)) shouldContainExactly listOf("s1e1", "s1e3")
                }
            }

            test("nothing of a request is only suggested because only later episodes are wanted from now on") {
                simulation().setUp(AutomationMode.OFF).run {
                    val site = addSite()
                    addTitle("show", "Long Show", mapOf(1 to aired.take(2)))
                    val request = approve()
                    base.automation.setMode(AutomationMode.ON, includesMissing = false)
                    publishSeason(site, "Long.Show", 1, 2)
                    live(3)
                    findDownloaded(versionOf(request)) shouldBe listOf("s1e1", "s1e2")
                }
            }
        }
    })
