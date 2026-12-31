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
package anystream.acquisition.wanted

import anystream.acquisition.AcquisitionException
import anystream.acquisition.automation.AutomationFixture
import anystream.acquisition.automation.RIVER_1080
import anystream.acquisition.automation.RIVER_720
import anystream.acquisition.automation.START_OF_DAY
import anystream.acquisition.automation.ShowSimulation
import anystream.acquisition.automation.SiteRequestKind
import anystream.acquisition.automation.TimelineSite
import anystream.acquisition.decision.PolicyType
import anystream.acquisition.decision.item
import anystream.acquisition.decision.withPolicy
import anystream.acquisition.provider.ReleaseCategory
import anystream.acquisition.provider.ReleaseProviderProblem
import anystream.acquisition.provider.StoredReleaseProviders
import anystream.acquisition.search.OpenedRelease
import anystream.acquisition.search.locate
import anystream.acquisition.search.open
import anystream.db.QualityProfileDao
import anystream.db.TEST_PROFILE
import anystream.db.bindTestDatabase
import anystream.models.AcquisitionReason
import anystream.models.AutomationMode
import anystream.models.ChosenBy
import anystream.models.ProviderProblem
import anystream.models.ReleaseProviderId
import anystream.models.RequestPurpose
import anystream.models.StoredSearchPurpose
import anystream.models.WantedVersionRow
import anystream.models.api.PolicyMissing
import anystream.models.api.ReleasePolicy
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val THANKS = ReleaseProviderId("thanks")

private fun TimelineSite.failWhenOpened(problem: ReleaseProviderProblem) {
    beforeAnswer = { request -> this.problem = problem.takeIf { request.kind == SiteRequestKind.OPEN } }
}

/** The time only passes while the site is asked for a release, as the database takes real time. */
@OptIn(ExperimentalCoroutinesApi::class)
private suspend fun TimelineSite.runWhileSlow(action: suspend () -> Unit) {
    val scheduler = TestCoroutineScheduler()
    val running = CoroutineScope(StandardTestDispatcher(scheduler)).async { action() }
    var count = 0
    while (running.isActive) {
        scheduler.runCurrent()
        if (findRequests(SiteRequestKind.OPEN).size > count) {
            count++
            // Not more, as a client that is asked next would be too slow as well.
            scheduler.advanceTimeBy(1.minutes)
        }
        delay(1.milliseconds)
    }
    running.await()
}

class SitesWithThanksTest :
    FunSpec({
        val db by bindTestDatabase()

        suspend fun AutomationFixture.countDownloads() = providerDao.countRequests(THANKS, isDownload = true, since = Instant.DISTANT_PAST)

        test("a release that needs thanks is only suggested, and never tried or counted") {
            AutomationFixture(db).setUp().run {
                val site = addSite("thanks", needsThanks = true)
                val version = addMovie()
                site.publish(RIVER_1080, 1)
                advance(5.days)
                findDownloads().shouldBeEmpty()
                val stored = findStored(version).shouldNotBeNull()
                stored.purpose shouldBe StoredSearchPurpose.SUGGESTED
                shouldThrow<AcquisitionException> { downloads.accept(stored.id, tracking.everybody) }.providerProblem shouldBe
                    ProviderProblem.THANKS_NEEDED
                site.findRequests(SiteRequestKind.OPEN).shouldBeEmpty()
                countDownloads() shouldBe 0
                providers
                    .find(THANKS)
                    .shouldNotBeNull()
                    .problem
                    .shouldBeNull()

                providerDao.save(providerDao.find(THANKS).shouldNotBeNull().copy(allowsThanks = true))
                downloads.accept(stored.id, tracking.everybody)
                findDownloaded() shouldBe listOf(RIVER_1080)
                countDownloads() shouldBe 1
            }
        }

        test("thanks are only posted again when a person wants that") {
            AutomationFixture(db).setUp().run {
                val site = addSite("thanks", needsThanks = true, allowsThanks = true)
                val version = addMovie()
                site.publish(RIVER_1080, 1)
                site.beforeAnswer = { request ->
                    site.problem = ReleaseProviderProblem.UNREACHABLE.takeIf { request.kind == SiteRequestKind.OPEN }
                }
                advance(1.days)
                site.findRequests(SiteRequestKind.OPEN).size shouldBe 1
                findDownloads().shouldBeEmpty()
                val stored = findStored(version).shouldNotBeNull()
                stored.purpose shouldBe StoredSearchPurpose.SUGGESTED

                site.beforeAnswer = { site.problem = null }
                advance(1.hours)
                downloads.accept(stored.id, tracking.everybody)
                findDownloaded() shouldBe listOf(RIVER_1080)
                site.findRequests(SiteRequestKind.OPEN).size shouldBe 2
            }
        }

        test("a release whose page couldn't be read after the thanks doesn't hold up another one") {
            AutomationFixture(db).setUp().run {
                val site = addSite("thanks", needsThanks = true, allowsThanks = true)
                val other = addSite("other")
                val version = addMovie()
                site.beforeAnswer = { request ->
                    site.problem = ReleaseProviderProblem.UNEXPECTED_ANSWER.takeIf { request.kind == SiteRequestKind.OPEN }
                }
                site.publish(RIVER_1080, 1)
                feeds.run()
                findStored(version).shouldNotBeNull().purpose shouldBe StoredSearchPurpose.SUGGESTED
                other.publish(RIVER_720, 2)
                advance(1.days)
                findDownloaded() shouldBe listOf(RIVER_720)
                site.findRequests(SiteRequestKind.OPEN).size shouldBe 1
            }
        }

        test("a release that was thanked for can still come from a site that needs nothing for it") {
            AutomationFixture(db).setUp().run {
                val site = addSite("thanks", needsThanks = true, allowsThanks = true)
                val other = addSite("other")
                addMovie()
                site.beforeAnswer = { request ->
                    site.problem = ReleaseProviderProblem.UNREACHABLE.takeIf { request.kind == SiteRequestKind.OPEN }
                }
                site.publish(RIVER_1080, 1)
                feeds.run()
                other.publish(RIVER_1080, 1)
                advance(1.days)
                findDownloads().single().providerId?.value shouldBe "other"
                site.findRequests(SiteRequestKind.OPEN).size shouldBe 1
            }
        }

        test("the next release after a failed download isn't one that was thanked for") {
            AutomationFixture(db).setUp().run {
                val site = addSite("thanks", needsThanks = true, allowsThanks = true)
                val other = addSite("other")
                addMovie()
                site.beforeAnswer = { request ->
                    site.problem = ReleaseProviderProblem.UNEXPECTED_ANSWER.takeIf { request.kind == SiteRequestKind.OPEN }
                }
                site.publish(RIVER_1080, 1)
                other.publish(RIVER_720, 2)
                feeds.run()
                val download = findDownloads().single()
                download.releaseTitle shouldBe RIVER_720
                searchDao.findResults(download.searchId.shouldNotBeNull()).map { it.releaseTitle } shouldBe listOf(RIVER_1080)
                site.beforeAnswer = { site.problem = null }
                fail(download, AcquisitionReason.STALLED)
                restart()
                advance(3.days)
                findDownloaded() shouldBe listOf(RIVER_720)
                site.findRequests(SiteRequestKind.OPEN).size shouldBe 1
            }
        }

        test("a suggestion that was never tried is downloaded once thanks are allowed") {
            AutomationFixture(db).setUp().run {
                val site = addSite("thanks", needsThanks = true)
                val version = addMovie()
                site.publish(RIVER_1080, 1)
                advance(1.days)
                findStored(version).shouldNotBeNull().purpose shouldBe StoredSearchPurpose.SUGGESTED
                providerDao.save(providerDao.find(THANKS).shouldNotBeNull().copy(allowsThanks = true))
                advance(5.days)
                findDownloaded() shouldBe listOf(RIVER_1080)
                site.findRequests(SiteRequestKind.OPEN).size shouldBe 1
            }
        }

        test("a failed try leaves the other releases their next one") {
            AutomationFixture(db).setUp().run {
                val site = addSite("thanks", needsThanks = true, allowsThanks = true)
                val other = addSite("other")
                val version = addMovie()
                // Its first search is over.
                advance(1.hours)
                site.beforeAnswer = { request ->
                    site.problem = ReleaseProviderProblem.UNEXPECTED_ANSWER.takeIf { request.kind == SiteRequestKind.OPEN }
                }
                other.beforeAnswer = { request ->
                    other.problem = ReleaseProviderProblem.UNREACHABLE.takeIf { request.kind == SiteRequestKind.OPEN }
                }
                site.publish(RIVER_1080, 1)
                other.publish(RIVER_720, 2)
                advance(20.minutes)
                findDownloads().shouldBeEmpty()
                findStored(version).shouldNotBeNull().purpose shouldBe StoredSearchPurpose.WAITING
                other.beforeAnswer = { other.problem = null }
                advance(3.hours)
                findDownloaded() shouldBe listOf(RIVER_720)
                site.findRequests(SiteRequestKind.OPEN).size shouldBe 1
            }
        }

        test("a release that was thanked for isn't forgotten when its other site fails later") {
            AutomationFixture(db).setUp().run {
                val site = addSite("thanks", needsThanks = true, allowsThanks = true)
                val other = addSite("other")
                addMovie()
                listOf(site, other).forEach { each ->
                    each.beforeAnswer = { request ->
                        each.problem = ReleaseProviderProblem.UNREACHABLE.takeIf { request.kind == SiteRequestKind.OPEN }
                    }
                    each.publish(RIVER_1080, 1)
                }
                advance(3.days)
                findDownloads().shouldBeEmpty()
                (other.findRequests(SiteRequestKind.OPEN).size > 1) shouldBe true
                restart()
                site.beforeAnswer = { site.problem = null }
                advance(3.days)
                site.findRequests(SiteRequestKind.OPEN).size shouldBe 1
                other.beforeAnswer = { other.problem = null }
                advance(3.days)
                findDownloads().single().providerId?.value shouldBe "other"
                site.findRequests(SiteRequestKind.OPEN).size shouldBe 1
            }
        }

        context("a season whose pack needs a person") {
            val airedAt = List(4) { START_OF_DAY - 400.days }

            /** The [pack] is at the first site, and single episodes appear at the other one after two days. */
            suspend fun ShowSimulation.offerPack(
                pack: TimelineSite,
                content: String = "S01",
            ): WantedVersionRow {
                val singles = addSite("singles", hasLatest = false)
                val version = addShow("show", "Old Show", mapOf(1 to airedAt), includesMissing = true)
                pack.publishShow(version, content, episodes = 4)
                repeat(4) { singles.publishShow(version, "S01E0${it + 1}", now + 2.days) }
                return version
            }

            /** They come one after the other, as only a few old ones of a show load at the same time. */
            suspend fun ShowSimulation.shouldLoadSingles(version: WantedVersionRow) {
                live(1)
                findDownloads(version).shouldBeEmpty()
                live(20)
                findDownloaded(version) shouldBe listOf("s1e1", "s1e2", "s1e3", "s1e4")
                findDownloads(version).map { it.providerId?.value }.distinct() shouldBe listOf("singles")
            }

            test("as it was thanked for, its single episodes come from another site") {
                ShowSimulation(db).setUp().run {
                    val site = addSite("thanks", needsThanks = true, allowsThanks = true)
                    site.failWhenOpened(ReleaseProviderProblem.UNEXPECTED_ANSWER)
                    val version = offerPack(site)
                    base.advance(12.hours)
                    items(version)
                        .values
                        .map { it.storedSearchId.shouldNotBeNull() }
                        .distinct()
                        .size shouldBe 1
                    restart()
                    shouldLoadSingles(version)
                    site.findRequests(SiteRequestKind.OPEN).size shouldBe 1
                }
            }

            test("as nobody has allowed thanks, its single episodes come from another site") {
                ShowSimulation(db).setUp().run {
                    val site = addSite("thanks", needsThanks = true)
                    shouldLoadSingles(offerPack(site))
                    site.findRequests(SiteRequestKind.OPEN).shouldBeEmpty()
                }
            }

            test("as its name says too little for the policy, its single episodes come from another site") {
                val profiles = QualityProfileDao(db)
                val policy = ReleasePolicy(listOf(item(PolicyType.CODEC, "h264", missing = PolicyMissing.REFUSE)))
                profiles.save(
                    profiles
                        .find(TEST_PROFILE)
                        .shouldNotBeNull()
                        .toProfile()
                        .withPolicy(policy, savedAt = null)
                        .toRow(),
                )
                ShowSimulation(db).setUp().run {
                    val site = addSite("site")
                    val singles = addSite("singles", hasLatest = false)
                    val version = addShow("show", "Old Show", mapOf(1 to airedAt), includesMissing = true)
                    site.publishShow("Old.Show.S01.1080p.WEB-DL-PLAIN", episodes = 4)
                    repeat(4) { singles.publishShow(version, "S01E0${it + 1}", now + 2.days) }
                    shouldLoadSingles(version)
                    site.findRequests(SiteRequestKind.OPEN).shouldBeEmpty()
                }
            }
        }

        for (hasOther in listOf(false, true)) {
            test("a site that is too slow gets thanks for only one release until it's asked again, also at another site: $hasOther") {
                AutomationFixture(db).setUp().run {
                    val site = addSite("thanks", needsThanks = true, allowsThanks = true)
                    if (hasOther) {
                        val other = addSite("other")
                        other.failWhenOpened(ReleaseProviderProblem.NOT_FOUND)
                        other.publish(RIVER_1080, 1)
                    }
                    site.publish(RIVER_1080, 1)
                    site.publish(RIVER_720, 2)
                    site.beforeAnswer = { request -> if (request.kind == SiteRequestKind.OPEN) awaitCancellation() }
                    val version = addMovie()
                    site.runWhileSlow { feeds.run() }
                    site.findRequests(SiteRequestKind.OPEN).size shouldBe 1
                    findStored(version).shouldNotBeNull().purpose shouldBe StoredSearchPurpose.WAITING
                    site.beforeAnswer = {}
                    advance(3.hours)
                    findDownloaded() shouldBe listOf(RIVER_720)
                    site.findRequests(SiteRequestKind.OPEN).size shouldBe 2
                }
            }
        }

        test("two tries that wait for the site at the same time ask for a release only once") {
            AutomationFixture(db).setUp().run {
                val site = addSite("thanks", needsThanks = true, allowsThanks = true)
                site.publish(RIVER_1080, 1)
                val account = providers.find(THANKS).shouldNotBeNull()
                val location = account.locate(
                    account.provider
                        .findLatest(ReleaseCategory.MOVIES, 1)
                        .releases
                        .single(),
                )
                val isAsked = CompletableDeferred<Unit>()
                val canAnswer = CompletableDeferred<Unit>()
                site.beforeAnswer = { request ->
                    // It doesn't pause the site.
                    site.problem = ReleaseProviderProblem.UNEXPECTED_ANSWER.takeIf { request.kind == SiteRequestKind.OPEN }
                    if (request.kind == SiteRequestKind.LATEST) {
                        isAsked.complete(Unit)
                        canAnswer.await()
                    }
                }
                val opened = coroutineScope {
                    launch { account.provider.findLatest(ReleaseCategory.MOVIES, 1) }
                    isAsked.await()
                    val tries = listOf(RequestPurpose.PERSON, RequestPurpose.PLANNED).map { purpose ->
                        async { providers.open(location, purpose, canThankAgain = false) }
                    }
                    // Until both have seen that there were no thanks yet.
                    delay(300.milliseconds)
                    canAnswer.complete(Unit)
                    tries.awaitAll()
                }
                opened.map { it.shouldBeInstanceOf<OpenedRelease.Failed>().problem } shouldBe
                    listOf(ProviderProblem.UNEXPECTED_ANSWER, ProviderProblem.THANKS_NEEDED)
                site.findRequests(SiteRequestKind.OPEN).size shouldBe 1
                providers.open(location, RequestPurpose.PERSON, canThankAgain = true)
                site.findRequests(SiteRequestKind.OPEN).size shouldBe 2
            }
        }

        test("a suggestion keeps the site that was thanked, also when another one isn't allowed to thank") {
            AutomationFixture(db).setUp().run {
                val site = addSite("thanks", needsThanks = true, allowsThanks = true)
                val other = addSite("other", needsThanks = true)
                val version = addMovie()
                site.failWhenOpened(ReleaseProviderProblem.UNEXPECTED_ANSWER)
                listOf(site, other).forEach { it.publish(RIVER_1080, 1) }
                feeds.run()
                val stored = findStored(version).shouldNotBeNull()
                stored.purpose shouldBe StoredSearchPurpose.SUGGESTED
                searchDao.findResults(stored.id).map { it.providerId.value } shouldBe listOf("thanks", "other")
                site.beforeAnswer = { site.problem = null }
                downloads.accept(stored.id, tracking.everybody)
                findDownloads().single().providerId shouldBe THANKS
            }
        }

        test("a release stays when only one of its sites doesn't have it and the other can't be asked now") {
            AutomationFixture(db).setUp().run {
                val gone = addSite("gone")
                val broken = addSite("other")
                val version = addMovie()
                gone.failWhenOpened(ReleaseProviderProblem.NOT_FOUND)
                broken.failWhenOpened(ReleaseProviderProblem.UNREACHABLE)
                listOf(gone, broken).forEach { it.publish(RIVER_1080, 1) }
                feeds.run()
                gone.findRequests(SiteRequestKind.OPEN).size shouldBe 1
                findStored(version).shouldNotBeNull().purpose shouldBe StoredSearchPurpose.WAITING
                broken.beforeAnswer = { broken.problem = null }
                clock.advance(30.seconds)
                advance(3.hours)
                findDownloads().single().providerId?.value shouldBe "other"
            }
        }

        for (isKnown in listOf(true, false)) {
            test("releases that wait aren't replaced by one that needs a person, thanked for before: $isKnown") {
                AutomationFixture(db).setUp().run {
                    val site = addSite("thanks", hasLatest = false, needsThanks = true, allowsThanks = true)
                    val other = addSite("other")
                    val version = addMovie()
                    // Its first search is over.
                    advance(1.hours)
                    site.failWhenOpened(ReleaseProviderProblem.UNEXPECTED_ANSWER)
                    other.failWhenOpened(ReleaseProviderProblem.UNREACHABLE)
                    site.publish(RIVER_1080, 1)
                    if (isKnown) providerDao.addThanks(THANKS, "thanks-$RIVER_1080", now)
                    other.publish(RIVER_720, 2)
                    clock.advance(15.minutes)
                    feeds.run()
                    val waiting = findStored(version).shouldNotBeNull()
                    waiting.purpose shouldBe StoredSearchPurpose.WAITING
                    clock.advance(30.seconds)
                    itemDao.update(version.id, version.metadataId) { it.copy(nextSearchAt = now) }
                    while (planner.run()) Unit
                    site.findRequests(SiteRequestKind.SEARCH).size shouldBe 2
                    site.findRequests(SiteRequestKind.OPEN).size shouldBe if (isKnown) 0 else 1
                    findStored(version) shouldBe waiting
                    findStoredTitles(version) shouldBe listOf(RIVER_720)
                    other.beforeAnswer = { other.problem = null }
                    advance(3.hours)
                    findDownloaded() shouldBe listOf(RIVER_720)
                }
            }
        }

        test("a search that somebody has asked for suggests it, as the person hasn't seen what it finds") {
            AutomationFixture(db).setUp().run {
                val site = addSite("thanks", needsThanks = true, allowsThanks = true)
                val version = addMovie()
                site.beforeAnswer = { request ->
                    site.problem = ReleaseProviderProblem.UNEXPECTED_ANSWER.takeIf { request.kind == SiteRequestKind.OPEN }
                }
                site.publish(RIVER_1080, 1)
                feeds.run()
                site.beforeAnswer = { site.problem = null }
                itemDao.update(version.id, version.metadataId) { it.copy(searchRequestedAt = now) }
                work()
                findStored(version).shouldNotBeNull().chosenBy shouldBe ChosenBy.SEARCH_NOW
                advance(1.days)
                findDownloads().shouldBeEmpty()
                val stored = findStored(version).shouldNotBeNull()
                stored.purpose shouldBe StoredSearchPurpose.SUGGESTED
                downloads.accept(stored.id, tracking.everybody)
                findDownloaded() shouldBe listOf(RIVER_1080)
                site.findRequests(SiteRequestKind.OPEN).size shouldBe 2
            }
        }

        test("another release is downloaded instead, also a worse one") {
            AutomationFixture(db).setUp().run {
                val site = addSite("thanks", needsThanks = true)
                val other = addSite("other")
                val version = addMovie()
                site.publish(RIVER_1080, 1)
                other.publish(RIVER_720, 2)
                advance(1.days)
                findDownloaded() shouldBe listOf(RIVER_720)
                site.findRequests(SiteRequestKind.OPEN).shouldBeEmpty()
                countDownloads() shouldBe 0
                findStored(version)?.purpose shouldBe null
            }
        }

        test("the same release comes from the site that needs nothing for it") {
            AutomationFixture(db).setUp().run {
                val site = addSite("thanks", needsThanks = true)
                val other = addSite("other")
                val version = addMovie()
                other.publish(RIVER_1080, 1)
                site.publish(RIVER_1080, 1)
                feeds.run()
                findDownloads().single().providerId?.value shouldBe "other"
                findStored(version).shouldBeNull()
            }
        }

        test("when the other site doesn't have it anymore, only the one that needs thanks is left") {
            AutomationFixture(db).setUp().run {
                val site = addSite("thanks", needsThanks = true)
                val other = addSite("other")
                val version = addMovie()
                other.publish(RIVER_1080, 1)
                site.publish(RIVER_1080, 1)
                other.beforeAnswer = { request ->
                    other.problem = ReleaseProviderProblem.NOT_FOUND.takeIf {
                        request.kind == SiteRequestKind.OPEN
                    }
                }
                feeds.run()
                findDownloads().shouldBeEmpty()
                val stored = findStored(version).shouldNotBeNull()
                stored.purpose shouldBe StoredSearchPurpose.SUGGESTED
                searchDao.findResults(stored.id).map { it.providerId } shouldBe listOf(THANKS)
                other.findRequests(SiteRequestKind.OPEN).size shouldBe 1
            }
        }

        test("what a search brings of an account that was removed meanwhile isn't stored") {
            AutomationFixture(db).setUp(AutomationMode.SUGGEST).run {
                val removed = addSite("first")
                val other = addSite("other")
                val both = addMovie()
                val single = addMovie("single", "Single Movie")
                listOf(removed, other).forEach { it.publish(RIVER_1080, 1) }
                removed.publish("Single.Movie.2026.1080p.WEB-DL.x264-GROUP", 2)
                val accounts = providers.shouldBeInstanceOf<StoredReleaseProviders>()
                val id = ReleaseProviderId("first")
                other.beforeAnswer = {
                    // Its releases are known by now, but not stored yet.
                    while (removed.requests.isEmpty()) delay(10.milliseconds)
                    CoroutineScope(EmptyCoroutineContext).launch(start = CoroutineStart.UNDISPATCHED) { accounts.remove(id) }.join()
                }
                feeds.run()
                accounts.isRemoved(id) shouldBe true
                searchDao.findResults(findStored(both).shouldNotBeNull().id).map { it.providerId.value } shouldBe listOf("other")
                findStored(single).shouldBeNull()
                clock.advance(15.minutes)
                other.beforeAnswer = {}
                feeds.run()
                findStored(both).shouldNotBeNull().purpose shouldBe StoredSearchPurpose.SUGGESTED
            }
        }
    })
