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
package anystream.acquisition.provider

import anystream.acquisition.SecretStore
import anystream.acquisition.TestClock
import anystream.db.ACQUISITION_TIME
import anystream.db.ReleaseProviderDao
import anystream.db.bindTestDatabase
import anystream.models.DownloadProtocol
import anystream.models.ProviderProblem
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseProviderRow
import anystream.models.RequestPurpose
import anystream.models.api.SiteCredential
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val MAGNET = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567"
private val SITE = ReleaseProviderId("site")
private val OTHER = ReleaseProviderId("other")
private val KEYED = ReleaseProviderId("keyed")

private object ReversedSecrets : SecretStore {
    override fun encrypt(text: String): String = text.reversed()

    override fun decrypt(text: String): String? = text.reversed().takeIf { it != "unreadable" }
}

private class FakeSites : ReleaseProviderFactory {
    /** The sites that were asked, one after the other. */
    val asked = mutableListOf<String>()
    val configs = mutableListOf<ReleaseProviderConfig>()
    var answer: suspend (String) -> Unit = {}
    var created = 0
    var closed = 0
    var isClosed = false

    /** Of the site that needs a key. An update can change it. */
    var keyedAddress = "https://${KEYED.value}.test"

    override val descriptions get() = listOf(SITE, OTHER, KEYED).map { id ->
        ReleaseProviderDescription(
            routeId = id.value,
            siteId = id.value,
            name = "Site ${id.value}",
            protocol = DownloadProtocol.TORRENT,
            addresses = listOf(if (id == KEYED) keyedAddress else "https://${id.value}.test"),
            abilities = findAbilities(),
            signIns = listOf(if (id == KEYED) setOf(SiteCredential.API_KEY) else emptySet()),
        )
    }

    override fun create(
        routeId: String,
        config: ReleaseProviderConfig,
    ): ReleaseProvider {
        created++
        return object : ReleaseProvider {
            override val id = routeId
            override val name = "Site $routeId"
            override val protocol = ReleaseProtocol.TORRENT
            override val abilities = findAbilities()

            override suspend fun search(query: ReleaseQuery): ReleasePage {
                ask(routeId, config)
                return ReleasePage(listOf(ReleaseMatch("1", "Example")))
            }

            override suspend fun open(
                release: ReleaseMatch,
                fileId: String?,
            ): DownloadSource {
                if (release.link != MAGNET) {
                    countSiteRequest(isFile = true)
                    ask(routeId, config)
                }
                return DownloadSource.ofMagnetLink(MAGNET)
            }

            override fun close() {
                closed++
            }
        }
    }

    override fun close() {
        isClosed = true
    }

    private suspend fun ask(
        routeId: String,
        config: ReleaseProviderConfig,
    ) {
        asked += routeId
        configs += config
        answer(routeId)
    }

    private fun findAbilities() =
        ReleaseProviderAbilities().apply {
            categories = setOf(ReleaseCategory.MOVIES)
            secondsBetweenRequests = 2
        }

    fun failWith(
        problem: ReleaseProviderProblem,
        retryAfterSeconds: Long? = null,
    ) {
        answer = { throw ReleaseProviderException(problem, "It failed", retryAfterSeconds) }
    }

    fun work() {
        answer = {}
    }
}

private fun row(
    id: ReleaseProviderId = SITE,
    build: ReleaseProviderRow.() -> ReleaseProviderRow = { this },
) = ReleaseProviderRow(
    id = id,
    routeId = id.value,
    isEnabled = true,
    address = null,
    secret = null,
    priority = 25,
    minimumSeeders = 1,
    ratioGoal = null,
    seedMinutesGoal = null,
    needsBothGoals = false,
    packRatioGoal = null,
    packSeedMinutesGoal = null,
    packNeedsBothGoals = false,
    multiLanguages = "[]",
    searchLimit = null,
    downloadLimit = null,
).build()

private suspend fun EnabledReleaseProvider.search() =
    provider.search(ReleaseQuery(ReleaseCategory.MOVIES).apply { text = "Example" }).releases

private suspend fun EnabledReleaseProvider.open(link: String = "https://site.test/1.torrent") =
    provider.open(ReleaseMatch("1", "Example").apply { this.link = link })

@OptIn(ExperimentalCoroutinesApi::class)
class StoredReleaseProvidersTest :
    FunSpec({
        val db by bindTestDatabase()

        class Server(
            val clock: TestClock = TestClock(),
            val sites: FakeSites = FakeSites(),
        ) {
            val dao = ReleaseProviderDao(db)
            val hidden = mutableSetOf<String>()
            var providers = create()

            fun create() = StoredReleaseProviders(dao, sites, ReversedSecrets, hidden::add, clock)

            suspend fun search(id: ReleaseProviderId = SITE) = providers.find(id).shouldNotBeNull().search()

            suspend fun findProblem(id: ReleaseProviderId = SITE): ReleaseProviderProblem =
                shouldThrow<ReleaseProviderException> { search(id) }.problem

            /** How long nothing is asked. */
            suspend fun findPause() = providers.findStatus(SITE).pausedUntil?.let { it - clock.now() }
        }

        test("nothing is searched until somebody turns it on") {
            val server = Server()
            server.providers.findEnabled().shouldBeEmpty()
            server.dao.save(row { copy(isEnabled = false) })
            server.dao.save(row(ReleaseProviderId("newer")))
            server.providers.findEnabled().shouldBeEmpty()
            server.providers.find(SITE).shouldBeNull()
        }

        test("settings become rules, and the first priority comes first") {
            val server = Server()
            server.dao.save(row(OTHER))
            server.dao.save(
                row {
                    copy(
                        address = "https://mirror.test",
                        priority = 3,
                        minimumSeeders = 5,
                        ratioGoal = 1.5,
                        packSeedMinutesGoal = 90,
                        multiLanguages = """["deu","eng"]""",
                    )
                },
            )
            val (site, other) = server.providers.findEnabled()
            other.id shouldBe OTHER
            other.seedingTarget.shouldBeNull()
            site.rules.priority shouldBe 3
            site.rules.minimumSeeders shouldBe 5
            site.rules.multiLanguages shouldBe setOf("deu", "eng")
            site.rules.isPaused shouldBe false
            site.seedingTarget?.ratio shouldBe 1.5
            site.packSeedingTarget?.time shouldBe 90.minutes
            site.search()
            other.search()
            server.sites.configs.map { it.address } shouldBe listOf("https://mirror.test", "https://other.test")
        }

        test("a site gets one request at a time, with a pause between them") {
            val server = Server()
            server.dao.save(row())
            var running = 0
            server.sites.answer = {
                running++ shouldBe 0
                delay(5.seconds)
                running--
            }
            runTest {
                val site = server.providers.find(SITE).shouldNotBeNull()
                val again = server.providers.find(SITE).shouldNotBeNull()
                listOf(site, again, site).map { async { it.search() } }.awaitAll()
                currentTime shouldBe 19_000L
            }
        }

        test("the pause grows with every failure and gets shorter again") {
            val server = Server()
            server.dao.save(row())
            server.clock.advance(1.hours)
            runTest {
                server.sites.failWith(ReleaseProviderProblem.UNREACHABLE)
                listOf(1.minutes, 5.minutes, 15.minutes, 30.minutes, 1.hours, 3.hours, 6.hours, 12.hours, 24.hours, 24.hours).forEach {
                    withClue(it) {
                        server.findProblem() shouldBe ReleaseProviderProblem.UNREACHABLE
                        server.findPause() shouldBe it
                        val count = server.sites.asked.size
                        server.findProblem() shouldBe ReleaseProviderProblem.UNREACHABLE
                        server.sites.asked.size shouldBe count
                        server.clock.advance(it)
                    }
                }
                server.sites.work()
                repeat(3) { server.search() }
                server.findPause().shouldBeNull()
                server.sites.failWith(ReleaseProviderProblem.BLOCKED)
                server.findProblem() shouldBe ReleaseProviderProblem.BLOCKED
                server.findPause() shouldBe 6.hours
            }
        }

        test("right after the start, pauses are short") {
            val server = Server()
            server.dao.save(row())
            server.sites.failWith(ReleaseProviderProblem.UNREACHABLE)
            runTest {
                listOf(1.minutes, 5.minutes, 5.minutes).forEach {
                    server.findProblem()
                    server.findPause() shouldBe it
                    server.clock.advance(it)
                }
            }
        }

        test("a pause survives a restart, and a clock that was wrong doesn't") {
            val server = Server()
            server.dao.save(row())
            server.sites.failWith(ReleaseProviderProblem.UNREACHABLE)
            server.findProblem()
            server.providers = server.create()
            server.sites.work()
            val site = server.providers.findEnabled().single()
            site.problem shouldBe ProviderProblem.UNREACHABLE
            site.pausedUntil shouldBe server.clock.now() + 1.minutes
            site.rules.isPaused shouldBe true
            shouldThrow<ReleaseProviderException> { site.search() }.retryAfterSeconds shouldBe 60L
            server.clock.advance(-(365.days))
            server.search().size shouldBe 1
        }

        test("a limit of the site is kept exactly, but isn't a failure") {
            val server = Server()
            server.dao.save(row())
            runTest {
                server.sites.failWith(ReleaseProviderProblem.LIMIT_REACHED, retryAfterSeconds = 90)
                server.findProblem() shouldBe ReleaseProviderProblem.LIMIT_REACHED
                server.findPause() shouldBe 90.seconds
                server.clock.advance(90.seconds)
                server.sites.failWith(ReleaseProviderProblem.LIMIT_REACHED)
                server.findProblem()
                server.findPause() shouldBe 1.hours
                server.clock.advance(1.hours)
                server.sites.failWith(ReleaseProviderProblem.LIMIT_REACHED, retryAfterSeconds = 1_000_000_000)
                server.findProblem()
                server.findPause() shouldBe 24.hours
                server.clock.advance(24.hours)
                server.sites.failWith(ReleaseProviderProblem.UNREACHABLE)
                server.findProblem()
                server.findPause() shouldBe 1.minutes
            }
        }

        test("a refused login waits for new settings") {
            val server = Server()
            server.dao.save(row())
            runTest {
                server.sites.failWith(ReleaseProviderProblem.LOGIN_REFUSED)
                server.findProblem()
                server.clock.advance(30.days)
                server.findProblem() shouldBe ReleaseProviderProblem.LOGIN_REFUSED
                server.sites.asked.size shouldBe 1
                server.providers.findEnabled().single().run {
                    problem shouldBe ProviderProblem.LOGIN_REFUSED
                    pausedUntil.shouldBeNull()
                }
                server.providers.findStatus(SITE).needsAttention shouldBe true
                server.providers.forget(SITE)
                server.sites.work()
                server.search().size shouldBe 1
                server.providers.findStatus(SITE).needsAttention shouldBe false
            }
        }

        test("an answer to a request with older settings doesn't count") {
            val server = Server()
            server.dao.save(row())
            server.sites.answer = {
                server.providers.forget(SITE)
                throw ReleaseProviderException(ReleaseProviderProblem.LOGIN_REFUSED, "Refused")
            }
            server.findProblem() shouldBe ReleaseProviderProblem.LOGIN_REFUSED
            server.providers
                .findStatus(SITE)
                .problem
                .shouldBeNull()
        }

        test("only an outage of hours needs attention") {
            val server = Server()
            server.dao.save(row())
            server.sites.failWith(ReleaseProviderProblem.UNREACHABLE)
            server.findProblem()
            server.clock.advance(5.hours)
            server.providers.findStatus(SITE).needsAttention shouldBe false
            server.clock.advance(1.hours)
            server.providers.findStatus(SITE).run {
                needsAttention shouldBe true
                problem shouldBe ProviderProblem.UNREACHABLE
                failedAt shouldBe ACQUISITION_TIME
                pausedUntil.shouldBeNull()
            }
            server.dao.save(row { copy(isEnabled = false) })
            server.providers.findStatus(SITE).needsAttention shouldBe false
        }

        test("the limits of the settings count for 24 hours, each for its own kind") {
            val server = Server()
            server.dao.save(row { copy(searchLimit = 2, downloadLimit = 1) })
            runTest {
                server.search()
                server.clock.advance(1.hours)
                server.search()
                server.findProblem() shouldBe ReleaseProviderProblem.LIMIT_REACHED
                server.findPause() shouldBe 23.hours
                server.sites.asked.size shouldBe 2

                val site = server.providers.find(SITE).shouldNotBeNull()
                site.problem shouldBe ProviderProblem.LIMIT_REACHED
                site.open()
                shouldThrow<ReleaseProviderException> { site.open() }.problem shouldBe ReleaseProviderProblem.LIMIT_REACHED
                // Nothing has to be loaded for this one.
                site.open(MAGNET).magnetLink shouldBe MAGNET
                server.providers.findStatus(SITE).run {
                    searchCount shouldBe 2
                    downloadCount shouldBe 1
                    needsAttention shouldBe false
                }
                server.clock.advance(23.hours)
                server.search().size shouldBe 1
            }
        }

        context("requests that nobody waits for") {
            suspend fun Server.ask(purpose: RequestPurpose): ReleaseProviderProblem? =
                try {
                    providers.find(SITE, purpose).shouldNotBeNull().search()
                    null
                } catch (e: ReleaseProviderException) {
                    e.problem
                }

            suspend fun Server.askUntilLimit(purpose: RequestPurpose): Int {
                var count = 0
                while (ask(purpose) == null) count++
                return count
            }

            test("only use a part of the limit, and the site isn't paused for people") {
                val server = Server()
                server.dao.save(row { copy(searchLimit = 10) })
                runTest {
                    server.askUntilLimit(RequestPurpose.FEED) shouldBe 4
                    server.askUntilLimit(RequestPurpose.PLANNED) shouldBe 3
                    server.askUntilLimit(RequestPurpose.FEED) shouldBe 0
                    server.providers
                        .findStatus(SITE)
                        .problem
                        .shouldBeNull()
                    server.askUntilLimit(RequestPurpose.PERSON) shouldBe 3
                }
            }

            test("count for the limit together with those of people") {
                val server = Server()
                server.dao.save(row { copy(searchLimit = 10) })
                runTest {
                    repeat(9) { server.ask(RequestPurpose.PERSON) }
                    server.askUntilLimit(RequestPurpose.PLANNED) shouldBe 1
                }
            }

            test("are at most 60 in an hour for planned searches") {
                val server = Server()
                server.dao.save(row())
                runTest {
                    server.askUntilLimit(RequestPurpose.PLANNED) shouldBe 60
                    server.ask(RequestPurpose.FEED).shouldBeNull()
                    server.ask(RequestPurpose.PERSON).shouldBeNull()
                    server.clock.advance(1.hours)
                    server.ask(RequestPurpose.PLANNED).shouldBeNull()
                }
            }

            test("leave some downloads for people") {
                val server = Server()
                server.dao.save(row { copy(downloadLimit = 10) })
                runTest {
                    val site = server.providers.find(SITE, RequestPurpose.PLANNED).shouldNotBeNull()
                    repeat(7) { site.open() }
                    shouldThrow<ReleaseProviderException> { site.open() }.problem shouldBe ReleaseProviderProblem.LIMIT_REACHED
                    val byPerson = server.providers.find(SITE).shouldNotBeNull()
                    repeat(3) { byPerson.open() }
                }
            }

            test("load the page of a file also when their part of the searches is used up") {
                val server = Server()
                server.dao.save(row { copy(searchLimit = 10) })
                runTest {
                    server.askUntilLimit(RequestPurpose.FEED) shouldBe 4
                    // The page, which isn't a file.
                    server.sites.answer = { countSiteRequest() }
                    val site = server.providers.find(SITE, RequestPurpose.FEED).shouldNotBeNull()
                    // Until the limit of the site itself.
                    repeat(6) { site.open() }
                    shouldThrow<ReleaseProviderException> { site.open() }.problem shouldBe ReleaseProviderProblem.LIMIT_REACHED
                }
            }

            test("don't hold up a person") {
                val server = Server()
                server.dao.save(row())
                val order = mutableListOf<RequestPurpose>()
                runTest {
                    suspend fun search(purpose: RequestPurpose) {
                        server.providers
                            .find(SITE, purpose)
                            .shouldNotBeNull()
                            .search()
                        order += purpose
                    }
                    var count = 0
                    // Only the first one is slow.
                    server.sites.answer = { if (count++ == 0) delay(100.seconds) }
                    val slow = async { search(RequestPurpose.PLANNED) }
                    delay(10.seconds)
                    val waiting = async { search(RequestPurpose.FEED) }
                    search(RequestPurpose.PERSON)
                    currentTime shouldBeLessThan 20_000L
                    listOf(slow, waiting).awaitAll()
                    order shouldBe listOf(RequestPurpose.PERSON, RequestPurpose.PLANNED, RequestPurpose.FEED)
                }
            }
        }

        test("a release that is gone or broken doesn't stop the others of the site") {
            val server = Server()
            server.dao.save(row())
            runTest {
                val site = server.providers.find(SITE).shouldNotBeNull()
                listOf(ReleaseProviderProblem.NOT_FOUND, ReleaseProviderProblem.UNEXPECTED_ANSWER).forEach { problem ->
                    server.sites.failWith(problem)
                    shouldThrow<ReleaseProviderException> { site.open() }.problem shouldBe problem
                }
                server.findPause().shouldBeNull()
                server.sites.failWith(ReleaseProviderProblem.UNREACHABLE)
                shouldThrow<ReleaseProviderException> { site.open() }
                server.findPause() shouldBe 1.minutes
                site.open(MAGNET).magnetLink shouldBe MAGNET
            }
        }

        test("without any connection, the pauses don't grow") {
            val server = Server()
            server.dao.save(row())
            server.dao.save(row(OTHER))
            server.clock.advance(1.hours)
            server.sites.failWith(ReleaseProviderProblem.UNREACHABLE)
            runTest {
                server.findProblem(OTHER)
                repeat(3) {
                    server.findProblem()
                    server.findPause() shouldBe 1.minutes
                    server.clock.advance(1.minutes)
                }
                // The other one works again, so it's only this one.
                server.sites.work()
                server.search(OTHER)
                server.sites.failWith(ReleaseProviderProblem.UNREACHABLE)
                server.findProblem()
                server.findPause() shouldBe 5.minutes
            }
        }

        test("something unexpected has a name too, and shows no address") {
            val server = Server()
            server.dao.save(row())
            server.sites.answer = { error("https://site.test/?key=hidden") }
            val error = shouldThrow<ReleaseProviderException> { server.search() }
            error.problem shouldBe ReleaseProviderProblem.UNEXPECTED_ANSWER
            error.stackTraceToString() shouldNotContain "key=hidden"
        }

        test("a site that needs a key isn't asked without a readable one") {
            val server = Server()
            server.dao.save(row(KEYED))
            server.findProblem(KEYED) shouldBe ReleaseProviderProblem.LOGIN_REFUSED
            server.dao.save(row(KEYED) { copy(secret = ReversedSecrets.encrypt("unreadable")) })
            server.findProblem(KEYED) shouldBe ReleaseProviderProblem.LOGIN_REFUSED
            server.providers.findStatus(KEYED).run {
                problem shouldBe ProviderProblem.LOGIN_REFUSED
                needsAttention shouldBe true
            }
            server.sites.asked.shouldBeEmpty()
            server.dao.save(row(KEYED) { copy(secret = ReversedSecrets.encrypt("right key")) })
            server.search(KEYED).size shouldBe 1
            server.sites.configs
                .single()
                .credentials shouldBe mapOf(SiteCredential.API_KEY to "right key")
            server.hidden shouldBe setOf("right key")
        }

        test("a test works for sites that are off or paused, and ends the pause of the same settings") {
            val server = Server()
            runTest {
                server.providers.test(row { copy(isEnabled = false) }).run {
                    isWorking shouldBe true
                    resultCount shouldBe 1
                }
                server.dao.save(row())
                server.sites.failWith(ReleaseProviderProblem.BLOCKED)
                server.findProblem()
                server.providers.test(row()).run {
                    isWorking shouldBe false
                    problem shouldBe ProviderProblem.BLOCKED
                }
                server.sites.work()
                server.providers.test(row { copy(address = "https://mirror.test") }).isWorking shouldBe true
                server.findPause() shouldBe 1.minutes
                server.providers.test(row()).isWorking shouldBe true
                server.findPause().shouldBeNull()
                server.providers.findStatus(SITE).searchCount shouldBe 5
                server.providers.test(row(KEYED)).problem shouldBe ProviderProblem.LOGIN_REFUSED
            }
        }

        test("all requests of a search count, and none is sent after the last allowed one") {
            val server = Server()
            server.dao.save(row { copy(searchLimit = 4) })
            var sent = 0
            server.sites.answer = {
                repeat(3) {
                    // Hidden by the search library, like all other errors.
                    runCatching { countSiteRequest() }.onFailure { throw IllegalStateException("No connection") }
                    sent++
                }
            }
            runTest {
                server.search()
                sent shouldBe 3
                server.findProblem() shouldBe ReleaseProviderProblem.LIMIT_REACHED
                sent shouldBe 4
                // Until the first one is a day old.
                server.findPause() shouldBe 24.hours
                server.findProblem() shouldBe ReleaseProviderProblem.LIMIT_REACHED
                server.sites.asked.size shouldBe 2
            }
        }

        test("a key isn't sent to the new address of its site") {
            val server = Server()
            val entered = server.providers.withCredentials(row(KEYED), mapOf(SiteCredential.API_KEY to "right key"))
            // An older server didn't store what it was entered for.
            server.dao.save(entered.copy(credentialsOrigin = null))
            server.providers.start()
            server.dao.find(KEYED)?.credentialsOrigin shouldBe entered.credentialsOrigin
            entered.credentialsOrigin shouldBe "${server.sites.keyedAddress}:443"
            runTest {
                server.search(KEYED)
                server.sites.keyedAddress = "https://moved.test"
                server.providers.start()
                server.findProblem(KEYED) shouldBe ReleaseProviderProblem.LOGIN_REFUSED
                server.providers.test(entered).problem shouldBe ProviderProblem.LOGIN_REFUSED
                server.sites.asked.size shouldBe 1
                server.providers.findStatus(KEYED).run {
                    problem shouldBe ProviderProblem.LOGIN_REFUSED
                    needsAttention shouldBe true
                }
                server.providers.readCredentials(entered) shouldBe emptyMap()
                server.hidden shouldContain "right key"

                // Another path is still the same site, and one that was chosen by the person doesn't move.
                server.dao.save(entered.copy(address = "https://${KEYED.value}.test/other"))
                server.search(KEYED)
                server.dao.save(server.providers.withCredentials(row(KEYED), mapOf(SiteCredential.API_KEY to "new key")))
                server.search(KEYED)
                server.sites.configs.map { it.address to it.credentials.values.single() } shouldBe listOf(
                    "https://${KEYED.value}.test" to "right key",
                    "https://${KEYED.value}.test/other" to "right key",
                    "https://moved.test" to "new key",
                )
            }
        }

        test("nothing is asked for an account that is about to be removed, also when it's saved meanwhile") {
            val server = Server()
            server.dao.save(row())
            val isStarted = CompletableDeferred<Unit>()
            val canGoOn = CompletableDeferred<Unit>()
            server.sites.answer = {
                isStarted.complete(Unit)
                canGoOn.await()
            }
            runTest {
                val site = server.providers.find(SITE).shouldNotBeNull()
                val running = async { site.search() }
                isStarted.await()
                val removing = async { server.providers.remove(SITE) }
                testScheduler.runCurrent()
                server.providers.isRemoved(SITE) shouldBe true
                server.dao.update(row { copy(priority = 1) }) shouldBe true
                server.providers.forget(SITE)
                server.providers.isRemoved(SITE) shouldBe true
                server.providers.find(SITE).shouldBeNull()
                shouldThrow<ReleaseProviderException> { site.search() }.problem shouldBe ReleaseProviderProblem.NOT_FOUND
                server.providers.test(row()).problem shouldBe ProviderProblem.NOT_FOUND
                removing.isCompleted shouldBe false
                canGoOn.complete(Unit)
                running.await().size shouldBe 1
                removing.await().shouldNotBeNull()
                server.sites.asked.size shouldBe 1
                server.dao.findAll().shouldBeEmpty()
                server.dao.countRequests(SITE, isDownload = false, since = Instant.DISTANT_PAST) shouldBe 0

                // It can be added again.
                server.dao.save(row())
                server.providers.forget(SITE)
                server.search().size shouldBe 1
            }
        }

        test("a removal doesn't wait forever for a request") {
            val server = Server()
            server.dao.save(row())
            val isStarted = CompletableDeferred<Unit>()
            val canGoOn = CompletableDeferred<Unit>()
            server.sites.answer = {
                isStarted.complete(Unit)
                canGoOn.await()
            }
            runTest {
                val site = server.providers.find(SITE).shouldNotBeNull()
                val running = async { site.search() }
                isStarted.await()
                val start = currentTime
                server.providers.remove(SITE).shouldNotBeNull()
                currentTime - start shouldBe 90_000L
                server.dao.findAll().shouldBeEmpty()
                server.sites.closed shouldBe 0
                canGoOn.complete(Unit)
                running.await().size shouldBe 1
                // Nothing of it comes back.
                server.sites.closed shouldBe 1
                server.dao.findStatuses().shouldBeEmpty()
                server.providers.isRemoved(SITE) shouldBe true
            }
        }

        test("an account keeps its session until its settings change or the server stops") {
            val server = Server()
            server.dao.save(row(KEYED) { copy(secret = ReversedSecrets.encrypt("right key")) })
            runTest {
                repeat(3) { server.search(KEYED) }
                server.sites.created shouldBe 1
                // Nothing that matters to the site.
                server.dao.save(row(KEYED) { copy(secret = ReversedSecrets.encrypt("right key"), priority = 1) })
                server.providers.forget(KEYED)
                server.search(KEYED)
                server.sites.created shouldBe 1
                server.sites.closed shouldBe 0

                // A request with the key before still ends.
                server.sites.answer = {
                    server.dao.save(row(KEYED) { copy(secret = ReversedSecrets.encrypt("new key")) })
                    server.providers.forget(KEYED)
                    server.sites.closed shouldBe 0
                }
                server.search(KEYED)
                server.sites.closed shouldBe 1
                server.sites.work()
                server.search(KEYED)
                server.sites.created shouldBe 2
                server.sites.configs
                    .last()
                    .credentials shouldBe mapOf(SiteCredential.API_KEY to "new key")
                server.providers.close()
                server.sites.closed shouldBe 2
                server.sites.isClosed shouldBe true
            }
        }
    })
