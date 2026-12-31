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
package anystream.presentation.settings.things

import anystream.models.DownloadProtocol
import anystream.models.ProviderProblem
import anystream.models.QualityProfileId
import anystream.models.ReleaseProviderId
import anystream.models.api.QualityProfileInfo
import anystream.models.api.QualityProfilesResponse
import anystream.models.api.ReleaseProviderBody
import anystream.models.api.ReleaseProviderCheck
import anystream.models.api.ReleaseProviderInfo
import anystream.models.api.ReleaseProviderSettings
import anystream.models.api.ReleaseProviderStatus
import anystream.models.api.ReleaseProvidersResponse
import anystream.models.api.SeedingGoalSettings
import anystream.presentation.FakeServer
import anystream.presentation.settings.pages.SettingFormPresenter
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.http.HttpMethod
import kotlin.time.Clock

private const val PROFILES = "/api/quality-profiles"

class SearchSitesPresenterTest :
    FunSpec({
        fun site(
            id: String = "bay",
            settings: ReleaseProviderSettings = ReleaseProviderSettings(isEnabled = true),
            protocol: DownloadProtocol = DownloadProtocol.TORRENT,
            hasKey: Boolean = false,
            status: ReleaseProviderStatus = ReleaseProviderStatus(),
        ) = ReleaseProviderInfo(
            id = ReleaseProviderId(id),
            name = id.uppercase(),
            protocol = protocol,
            addresses = listOf("https://$id.test", "https://$id-two.test"),
            needsKey = protocol == DownloadProtocol.USENET,
            categories = listOf("MOVIES", "SHOWS"),
            settings = settings,
            hasKey = hasKey,
            status = status,
        )

        fun nzb(
            hasKey: Boolean = true,
            isEnabled: Boolean = true,
        ) = site("nzb", ReleaseProviderSettings(isEnabled = isEnabled), DownloadProtocol.USENET, hasKey)

        fun server(vararg sites: ReleaseProviderInfo) =
            FakeServer().apply {
                answer(SITES, ReleaseProvidersResponse(sites.toList()))
                sites.forEach {
                    answer("$SITES/${it.id}", it)
                    answer("$SITES/${it.id}/check", ReleaseProviderCheck(isWorking = true, resultCount = 5))
                }
            }

        fun FakeServer.presenter() = sitesPresenter()

        test("the list says what a site has and what is wrong with it") {
            val failed = ReleaseProviderStatus(ProviderProblem.UNREACHABLE, failedAt = Clock.System.now(), needsAttention = true)
            val server =
                server(
                    site(),
                    site("off", ReleaseProviderSettings()),
                    site("down", status = failed),
                    nzb(hasKey = false, isEnabled = false),
                )
            showThings(server.presenter()) {
                val things = await { it.items != null }
                things.add.shouldBeNull()
                things.item("bay").text shouldBe "Torrents · Movies, shows"
                things.item("off").state shouldBe ThingState.OFF
                things.item("down").state shouldBe ThingState.WARNING
                things.item("down").text shouldBe "The site can't be reached"
                things.item("off").actions.map { it.id } shouldContain "turn"
                // It has to get its key first.
                things.item("nzb").actions.shouldBeEmpty()
            }
        }

        test("the web form saves only what was changed") {
            val saved = ReleaseProviderSettings(
                isEnabled = true,
                priority = 23,
                minimumSeeders = 3,
                seedingGoal = SeedingGoalSettings(ratio = 1.25, minutes = 1000),
                multiLanguages = listOf("eng"),
            )
            val server = server(site(settings = saved))
            showThings(server.presenter(), openId = "bay", isOneForm = true) {
                enter("seeders", "5")
                awaitForm().onSave()
                await { server.count(HttpMethod.Put, "$SITES/bay") == 1 }
            }
            val body = server.sent<ReleaseProviderBody>(HttpMethod.Put, "$SITES/bay").single()
            body.key.shouldBeNull()
            body.settings shouldBe saved.with(minimumSeeders = 5)
        }

        test("the time of a seeding goal is saved as minutes") {
            val server = server(site())
            showThings(server.presenter(), openId = "bay", isOneForm = true) {
                enter("seeding", "own")
                enter("seeding.time", "7200")
                awaitForm().onSave()
                await { server.count(HttpMethod.Put, "$SITES/bay") == 1 }
            }
            server
                .sent<ReleaseProviderBody>(HttpMethod.Put, "$SITES/bay")
                .single()
                .settings.seedingGoal shouldBe SeedingGoalSettings(ratio = null, minutes = 120)
        }

        test("a seeding goal is shown in hours or days") {
            fun text(minutes: Int): String? {
                val settings = ReleaseProviderSettings(isEnabled = true, seedingGoal = SeedingGoalSettings(minutes = minutes))
                var found: String? = null
                showThings(server(site(settings = settings)).presenter(), openId = "bay") {
                    found = awaitPage().topic("seeding").text
                }
                return found
            }
            text(120) shouldBe "Until 2 hours"
            text(1440) shouldBe "Until 1 day"
        }

        test("a goal without a ratio and a time isn't one") {
            val server = server(site())
            showThings(server.presenter(), openId = "bay", isOneForm = true) {
                enter("seeding", "own")
                awaitForm().onSave()
                awaitForm { it.errorCount > 0 }.row("seeding.ratio").error shouldBe "Enter a ratio or a time."
            }
            server.count(HttpMethod.Put, "$SITES/bay") shouldBe 0
        }

        test("Usenet has a key and nothing about seeders") {
            val server = server(nzb())
            showThings(server.presenter(), openId = "nzb", isOneForm = true) {
                val ids = awaitForm().rows.map { it.id }
                ids shouldContain "key"
                ids shouldNotContain "seeders"
                ids shouldNotContain "seeding"
            }
        }

        test("a saved key is never sent to another address") {
            val server = server(nzb())
            showThings(server.presenter(), openId = "nzb", isOneForm = true) {
                enter("address", "other")
                enter("other-address", "https://mirror.test")
                awaitForm().onTest.shouldNotBeNull().invoke()
                awaitForm { it.row("key").error != null }.row("key").error.orEmpty() shouldContain "for this address"
                awaitForm { !it.isBusy }.onSave()
                awaitForm { !it.isBusy && it.errorCount > 0 }
                server.count(HttpMethod.Post, "$SITES/nzb/check") shouldBe 0
                server.count(HttpMethod.Put, "$SITES/nzb") shouldBe 0
                enter("key", "s3cret")
                await().toString() shouldNotContain "s3cret"
                awaitForm().onSave()
                await { server.count(HttpMethod.Put, "$SITES/nzb") == 1 }
            }
            val body = server.sent<ReleaseProviderBody>(HttpMethod.Put, "$SITES/nzb").single()
            body.key shouldBe "s3cret"
            body.settings.address shouldBe "https://mirror.test"
        }

        test("a wrong key is told before it's saved, which is still possible") {
            val server = server(nzb(hasKey = false, isEnabled = false))
            server.answer("$SITES/nzb/check", ReleaseProviderCheck(isWorking = false, problem = ProviderProblem.LOGIN_REFUSED))
            showThings(server.presenter(), openId = "nzb", isOneForm = true) {
                enter("on", "true")
                awaitForm().onSave()
                awaitForm { it.errorCount > 0 }.row("key").error shouldBe "Enter the API key."
                enter("key", "wrong")
                awaitForm().onSave()
                val refused = awaitForm { it.onSaveAnyway != null && !it.isBusy }
                refused.row("key").error shouldBe "The site refused the API key."
                server.count(HttpMethod.Put, "$SITES/nzb") shouldBe 0
                refused.onSaveAnyway.shouldNotBeNull().invoke()
                await { server.count(HttpMethod.Put, "$SITES/nzb") == 1 }
            }
        }

        test("the apps get topics, and the test tells its result on the page") {
            val server = server(site())
            showThings(server.presenter(), openId = "bay") {
                val page = awaitPage()
                page.topics shouldContainExactly listOf("connection", "choice", "seeding", "languages", "limits")
                page.actions.run("test")
                awaitPage { opened -> opened.rows.any { it is ThingRow.Run && it.result?.text == "BAY works." } }
                page.switch("on").onChange(false)
                await { server.count(HttpMethod.Put, "$SITES/bay") == 1 }
            }
            server
                .sent<ReleaseProviderBody>(HttpMethod.Put, "$SITES/bay")
                .single()
                .settings.isEnabled shouldBe false
        }

        test("a site of an older server can't be added or removed") {
            val server = server(site())
            showThings(server.presenter()) {
                await { it.items != null }.item("bay").actions.map { it.id } shouldContainExactly listOf("test", "turn")
                openId = NEW_THING
                await { openId == null && it.feedback != null }.feedback?.text shouldBe "Update your server to add sites."
                await().addSite.shouldBeNull()
            }
            server.requests.none { "catalog" in it.url.encodedPath } shouldBe true
        }

        test("another quality is used for new titles") {
            val hd =
                QualityProfileInfo(QualityProfileId("hd"), "1080p", isDefault = true, listOf(listOf("1080p WEB-DL"), listOf("720p WEB-DL")))
            val uhd = QualityProfileInfo(QualityProfileId("uhd"), "2160p", qualities = listOf(listOf("2160p WEB-DL")))
            val server = FakeServer()
            server.answer(PROFILES, QualityProfilesResponse(listOf(hd, uhd)))
            server.answer("$PROFILES/uhd/default", "")
            showThings(QualityProfilesPresenter(server.client())) {
                val things = await { it.items != null }
                things.item("hd").text shouldBe "For new titles · 1080p, otherwise 720p"
                things.item("hd").actions.shouldBeEmpty()
                things.item("uhd").text shouldBe "Only 2160p"
                things.item("uhd").actions.run("default")
                await { server.count(HttpMethod.Put, "$PROFILES/uhd/default") == 1 }
            }
        }
    })
