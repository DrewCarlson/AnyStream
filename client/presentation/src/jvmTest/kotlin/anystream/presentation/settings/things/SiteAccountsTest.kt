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

import anystream.models.ProviderProblem
import anystream.models.api.CatalogSite
import anystream.models.api.ReleaseProviderBody
import anystream.models.api.ReleaseProviderCheck
import anystream.models.api.ReleaseProviderInfo
import anystream.models.api.ReleaseProviderSettings
import anystream.models.api.ReleaseProviderStatus
import anystream.models.api.ReleaseProvidersResponse
import anystream.models.api.SiteCredential
import anystream.presentation.FakeServer
import anystream.presentation.settings.pages.SettingControl
import anystream.presentation.settings.pages.SettingFormPresenter
import anystream.presentation.settings.pages.SettingInput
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
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlin.time.Instant

internal const val SITES = "/api/release-providers"

internal fun FakeServer.sitesPresenter(): SearchSitesPresenter {
    val client = client()
    return SearchSitesPresenter(client, SettingFormPresenter(), AddSitePresenter(client, StepsPresenter()))
}

/** The sites that were added to a server that knows several hundred. */
class SiteAccountsTest :
    FunSpec({
        fun server(vararg sites: ReleaseProviderInfo) =
            FakeServer().apply {
                answer(SITES, ReleaseProvidersResponse(sites.toList()))
                sites.forEach {
                    answer("$SITES/${it.id}", it)
                    answer("$SITES/${it.id}/check", ReleaseProviderCheck(isWorking = true, resultCount = 5))
                }
            }

        fun FakeServer.saved(id: String): ReleaseProviderBody = sent<ReleaseProviderBody>(HttpMethod.Put, "$SITES/$id").single()

        val twin = FakeSites.account(FakeSites.twin, FakeSites.twin.routes.last())

        test("without a site there is something to press") {
            showThings(server().sitesPresenter()) {
                val things = await { it.items != null }
                things.items.shouldNotBeNull().shouldBeEmpty()
                things.emptyTitle shouldBe "No sites yet"
                things.add?.title shouldBe "Add a site"
            }
        }

        test("the list has every account with what is wrong with it") {
            val off = FakeSites.account(FakeSites.bay, settings = ReleaseProviderSettings(name = "Mine"))
            showThings(server(*(FakeSites.accounts.drop(1) + off).toTypedArray()).sitesPresenter()) {
                val things = await { it.items != null }
                things.item("nordzb").text shouldBe "Usenet · Movies, shows, books"
                things.item("bay").title shouldBe "Mine"
                things.item("bay").text shouldBe "bay.test · Torrents · Movies, shows · Off"
                things.item("bay").state shouldBe ThingState.OFF
                things.item("twin-html").text shouldBe
                    "The site refused the username or password · If your account asks for a two-factor code, enter a new one"
                things.item("kindred").text shouldBe "Torrents · Movies, shows · Only searched, as thanks are off"
                things.item("gone").state shouldBe ThingState.WARNING
                things.item("gone").actions.map { it.id } shouldContainExactly listOf("remove")
                things.item("kindred").actions.map { it.id } shouldContainExactly listOf("test", "turn", "remove")
            }
        }

        test("the drawn list is what the presenter makes") {
            showThings(server(*FakeSites.accounts.toTypedArray()).sitesPresenter()) {
                val items = await { it.items != null }.items.orEmpty()
                val fake = FakeSites.list.items.orEmpty()
                items.map { it.title } shouldContainExactly fake.map { it.title }
                items.map { it.state }.filterIndexed { index, _ -> index != 2 } shouldContainExactly
                    fake.map { it.state }.filterIndexed { index, _ -> index != 2 }
                items[3].text shouldBe fake[3].text
            }
        }

        test("the fake for the clients adds and removes like the real one") {
            showThings(FakeSitesPresenter()) {
                await().add.shouldNotBeNull().onRun()
                val search = await { it.addSite != null }.addSite.shouldNotBeNull().search
                search.onTextChange("twin")
                val found = await {
                    it.addSite
                        ?.search
                        ?.sites
                        ?.size == 1
                }.addSite?.search?.sites.orEmpty().single()
                found.onChoose.shouldNotBeNull().invoke()
                await { it.addSite?.form != null }
                    .addSite
                    ?.form
                    ?.form
                    ?.onSave
                    ?.invoke()
                await { it.addSite == null && it.items?.size == 1 }.feedback?.text shouldBe "Twin Harbor was added"
                openId = "twin"
                awaitPage().actions.run("remove")
                confirm()
                await { it.items?.isEmpty() == true }
            }
        }

        test("a site is removed after a question, also one that the server doesn't support anymore") {
            listOf(true, false).forEach { isOneForm ->
                val server = server(FakeSites.gone, FakeSites.account(FakeSites.bay))
                showThings(server.sitesPresenter(), openId = "gone", isOneForm = isOneForm) {
                    val page = awaitPage()
                    page.form.shouldBeNull()
                    page.warning shouldBe "Your server doesn't support this site anymore. It can only be removed."
                    page.actions.run("remove")
                    val question = awaitPage { it.question != null }.question.shouldNotBeNull()
                    question.title shouldBe "Remove Old Lantern?"
                    server.answer(SITES, ReleaseProvidersResponse(listOf(FakeSites.account(FakeSites.bay))))
                    question.onConfirm()
                    val things = await { openId == null && it.items?.size == 1 && it.feedback != null }
                    things.feedback?.text shouldBe "Old Lantern was removed"
                }
                server.count(HttpMethod.Delete, "$SITES/gone") shouldBe 1
            }
        }

        test("a removal that fails leaves the site and says so") {
            val server = server(FakeSites.account(FakeSites.bay))
            server.statuses["$SITES/bay"] = HttpStatusCode.InternalServerError
            showThings(server.sitesPresenter(), openId = "bay") {
                awaitPage().actions.run("remove")
                confirm()
                awaitPage { it.question?.error != null }
                await().items?.size shouldBe 1
            }
        }

        test("the form has all that the way to sign in needs") {
            showThings(server(twin).sitesPresenter(), openId = "twin-html", isOneForm = true) {
                val form = awaitForm()
                form.rows.map { it.id }.take(7) shouldContainExactly
                    listOf("on", "sign-in", "username", "password", "pin", "address", "name")
                (form.row("username").control as SettingControl.Secret).isSaved shouldBe true
                // An old code is of no use.
                (form.row("pin").control as SettingControl.Secret).isSaved shouldBe false
                enter("sign-in", "1")
                val ids = awaitForm { "cookies" in it.rows.map { row -> row.id } }.rows.map { it.id }
                ids shouldContain "user-agent"
                ids shouldNotContain "password"
            }
        }

        test("another way to sign in removes what the old one had") {
            val server = server(twin)
            showThings(server.sitesPresenter(), openId = "twin-html", isOneForm = true) {
                enter("sign-in", "1")
                awaitForm { form -> form.rows.any { it.id == "cookies" } }.onSave()
                awaitForm { it.errorCount > 0 }.row("cookies").error shouldBe "Enter the cookies."
                enter("cookies", "s3cret")
                awaitForm().onSave()
                awaitForm { it.errorCount > 1 }.row("cookies").error shouldBe "Enter them like \"name=value; other=value\"."
                enter("cookies", "uid=s3cret")
                enter("user-agent", "Browser/1")
                await().toString() shouldNotContain "s3cret"
                awaitForm().onSave()
                await { openId == null }
            }
            val body = server.saved("twin-html")
            body.credentials shouldBe mapOf("COOKIES" to "uid=s3cret", "USERNAME" to "", "PASSWORD" to "")
            body.key.shouldBeNull()
            body.settings.userAgent shouldBe "Browser/1"
        }

        test("only a new value is sent, and never one to another address") {
            val server = server(twin)
            showThings(server.sitesPresenter(), openId = "twin-html", isOneForm = true) {
                enter("address", "https://twin-mirror.test")
                awaitForm().onSave()
                awaitForm { it.errorCount > 0 }.row("username").error.orEmpty() shouldBe "Enter it again for this address"
                enter("username", "kim")
                awaitForm().onSave()
                awaitForm { it.row("password").error != null }
                server.count(HttpMethod.Put, "$SITES/twin-html") shouldBe 0
                enter("password", "pass word")
                awaitForm().onSave()
                await { openId == null }
            }
            val body = server.saved("twin-html")
            body.credentials shouldBe mapOf("USERNAME" to "kim", "PASSWORD" to "pass word")
            body.settings.address shouldBe "https://twin-mirror.test"
        }

        test("a new key of a site with only that is sent like all others") {
            val server = server(FakeSites.account(FakeSites.nordzb))
            showThings(server.sitesPresenter(), openId = "nordzb", isOneForm = true) {
                enter("key", "new")
                awaitForm().onSave()
                await { openId == null }
            }
            val body = server.saved("nordzb")
            body.credentials shouldBe mapOf("API_KEY" to "new")
            body.key.shouldBeNull()
        }

        test("an address without https is only saved by somebody who knows it") {
            val server = server(twin)
            showThings(server.sitesPresenter(), openId = "twin-html", isOneForm = true) {
                enter("address", "other")
                enter("other-address", "http://twin.test")
                awaitForm { form -> form.rows.any { it.id == "not-encrypted" } }
                enter("username", "kim")
                enter("password", "pass")
                awaitForm().onSave()
                val warned = awaitForm { it.onSaveAnyway != null && !it.isBusy }
                warned.row("other-address").error shouldBe NOT_ENCRYPTED_TEXT
                server.count(HttpMethod.Post, "$SITES/twin-html/check") shouldBe 0
                warned.onSaveAnyway.shouldNotBeNull().invoke()
                await { openId == null }
            }
            server.saved("twin-html").settings.address shouldBe "http://twin.test"
        }

        test("a refused sign-in is told at its field") {
            val server = server(twin)
            server.answer("$SITES/twin-html/check", ReleaseProviderCheck(isWorking = false, problem = ProviderProblem.LOGIN_REFUSED))
            showThings(server.sitesPresenter(), openId = "twin-html") {
                awaitPage().topic("connection").onOpen()
                enter("password", "wrong")
                awaitForm().onSave()
                awaitForm { it.onSaveAnyway != null }.row("password").error shouldBe "The site refused the username or password."
            }
            server.count(HttpMethod.Put, "$SITES/twin-html") shouldBe 0
        }

        test("the name and thanks have their own topics, and nothing else is lost") {
            val saved = ReleaseProviderSettings(isEnabled = true, userAgent = "Browser/1", priority = 23)
            val server = server(FakeSites.account(FakeSites.kindred, settings = saved))
            showThings(server.sitesPresenter(), openId = "kindred") {
                val page = awaitPage()
                page.warning shouldBe "Nothing is downloaded from this site until you allow thanks."
                page.topics shouldContainExactly
                    listOf("connection", "name", "choice", "seeding", "thanks", "languages", "limits")
                page.topic("thanks").text shouldBe "Off"
                page.topic("thanks").onOpen()
                enter("thanks", "true")
                awaitForm { form -> form.rows.any { it.id == "thanks-comment" } }.onSave()
                awaitForm { it.errorCount > 0 }.row("thanks-comment").error shouldBe "Enter a comment."
                enter("thanks-comment", "Thank you")
                awaitForm().onSave()
                awaitPage { it.form == null }.topic("name").onOpen()
                enter("name", " Kim's ")
                awaitForm().onSave()
                awaitPage { it.form == null }
            }
            val (thanks, name) = server.sent<ReleaseProviderBody>(HttpMethod.Put, "$SITES/kindred")
            thanks.settings shouldBe saved.with(allowsThanks = true, thanksComment = "Thank you")
            name.settings shouldBe saved.with(name = "Kim's")
            thanks.credentials shouldBe emptyMap()
        }

        test("what can't be read anymore has to be entered again before the site is on") {
            val lost = FakeSites.account(
                site = FakeSites.kindred,
                settings = ReleaseProviderSettings(),
                saved = listOf(SiteCredential.COOKIES, SiteCredential.CSRF_TOKEN),
                isKeyUnreadable = true,
            )
            showThings(server(lost).sitesPresenter(), openId = "kindred") {
                awaitPage().warning shouldBe "What you sign in with can't be read anymore. Enter it again."
                await().item("kindred").actions.map { it.id } shouldContainExactly listOf("remove")
            }
        }

        fun FakeServer.checked(id: String) = sent<ReleaseProviderBody>(HttpMethod.Post, "$SITES/$id/check")

        val refused = ReleaseProviderCheck(isWorking = false, problem = ProviderProblem.LOGIN_REFUSED)

        /** Needs no account, but takes a key. */
        val open = CatalogSite("open", "Open Field", listOf(FakeSites.route("open", optionalFields = listOf(SiteCredential.API_KEY))))

        test("a key that isn't necessary isn't sent without https before somebody agrees") {
            val server = server(FakeSites.account(open))
            showThings(server.sitesPresenter(), openId = "open", isOneForm = true) {
                enter("address", "other")
                enter("other-address", "http://open.test")
                awaitForm().rows.map { it.id } shouldNotContain "not-encrypted"
                enter("key", "s3cret")
                awaitForm().rows.map { it.id } shouldContain "not-encrypted"
                awaitForm().onSave()
                val warned = awaitForm { it.onSaveAnyway != null && !it.isBusy }
                warned.row("other-address").error shouldBe NOT_ENCRYPTED_TEXT
                server.checked("open").shouldBeEmpty()
                warned.onSaveAnyway.shouldNotBeNull().invoke()
                await { openId == null }
            }
            server.checked("open").size shouldBe 1
            server.saved("open").credentials shouldBe mapOf("API_KEY" to "s3cret")
        }

        test("what was entered for another way to sign in doesn't matter anymore") {
            val server = server(twin)
            showThings(server.sitesPresenter(), openId = "twin-html", isOneForm = true) {
                enter("sign-in", "1")
                enter("cookies", "abc")
                enter("user-agent", "x".repeat(600))
                enter("sign-in", "0")
                enter("priority", "HIGH")
                awaitForm().onSave()
                await { openId == null }
            }
            server.saved("twin-html").credentials shouldBe emptyMap()
            server.checked("twin-html").shouldBeEmpty()
        }

        test("a refusal is told at a field that is shown") {
            val server = server(twin)
            server.answer("$SITES/twin-html/check", refused)
            showThings(server.sitesPresenter(), openId = "twin-html", isOneForm = true) {
                enter("password", "former")
                enter("sign-in", "1")
                enter("cookies", "uid=1")
                awaitForm().onSave()
                val form = awaitForm { it.onSaveAnyway != null }
                form.firstError shouldBe "cookies"
                form.row("cookies").error shouldBe "The site refused the cookies."
            }
        }

        test("a site that is on needs its sign-in, also where the switch isn't shown") {
            val server = server(twin)
            showThings(server.sitesPresenter(), openId = "twin-html") {
                awaitPage().topic("connection").onOpen()
                enter("sign-in", "1")
                awaitForm().onSave()
                awaitForm { it.errorCount > 0 }.row("cookies").error shouldBe "Enter the cookies."
            }
            server.count(HttpMethod.Put, "$SITES/twin-html") shouldBe 0
        }

        test("a site that is off can be saved without its sign-in") {
            val off = FakeSites.account(FakeSites.twin, FakeSites.twin.routes.last(), settings = ReleaseProviderSettings())
            showThings(server(off).sitesPresenter(), openId = "twin-html") {
                awaitPage().topic("connection").onOpen()
                enter("sign-in", "1")
                awaitForm().onSave()
                awaitPage { it.form == null }
            }
        }

        test("a two-factor code is only used once") {
            val server = server(twin)
            showThings(server.sitesPresenter(), openId = "twin-html", isOneForm = true) {
                enter("pin", "123456")
                awaitForm().onTest.shouldNotBeNull().invoke()
                awaitForm { it.testResult != null && !it.isBusy }.testResult?.text shouldBe "Twin Harbor works."
                awaitForm().onSave()
                await { openId == null }
            }
            server.checked("twin-html").size shouldBe 1
            server.saved("twin-html").credentials shouldBe mapOf("PIN" to "123456")
        }

        test("agreeing to an address without https doesn't hide that the sign-in is wrong") {
            val server = server(twin)
            server.answer("$SITES/twin-html/check", refused)
            showThings(server.sitesPresenter(), openId = "twin-html", isOneForm = true) {
                enter("address", "other")
                enter("other-address", "http://twin.test")
                enter("username", "kim")
                enter("password", "wrong")
                awaitForm().onSave()
                awaitForm { it.onSaveAnyway != null && !it.isBusy }.onSaveAnyway.shouldNotBeNull().invoke()
                val warned = awaitForm { it.row("username").error != null && !it.isBusy }
                warned.row("username").error shouldBe "The site refused the username or password."
                server.count(HttpMethod.Put, "$SITES/twin-html") shouldBe 0
                warned.onSaveAnyway.shouldNotBeNull().invoke()
                await { openId == null }
            }
            server.checked("twin-html").size shouldBe 1
            server.count(HttpMethod.Put, "$SITES/twin-html") shouldBe 1
        }

        test("the texts have the name of the site and not that of the account") {
            val key = FakeSites.account(FakeSites.nordzb, settings = ReleaseProviderSettings(isEnabled = true, name = "Kim"))
            val thanks = FakeSites.account(FakeSites.kindred, settings = ReleaseProviderSettings(isEnabled = true, name = "Kim"))
            val server = server(key, thanks)
            showThings(server.sitesPresenter(), openId = "nordzb", isOneForm = true) {
                val form = awaitForm()
                form.title shouldBe "Kim"
                form.row("key").help shouldBe "You find it in your Nordzb account."
                (form.row("name").control as SettingControl.Text).example.shouldBeNull()
            }
            showThings(server.sitesPresenter(), openId = "kindred", isOneForm = true) {
                val form = awaitForm()
                form.rows.mapNotNull { it.help }.none { "Kim" in it } shouldBe true
                form.row("thanks").help.orEmpty() shouldContain "${FakeSites.kindred.name} only gives out a file"
            }
        }

        test("an older server only tells the name of the account, so the host stands for the site") {
            val settings = ReleaseProviderSettings(isEnabled = true, name = "Kim")
            val server = server(FakeSites.account(FakeSites.nordzb, settings = settings, siteName = null))
            showThings(server.sitesPresenter(), openId = "nordzb", isOneForm = true) {
                awaitForm().row("key").help shouldBe "You find it in your nordzb.test account."
            }
        }

        test("a two-factor code that is always needed is only asked for with another address") {
            val fields = listOf(SiteCredential.USERNAME, SiteCredential.PASSWORD, SiteCredential.PIN)
            val route = FakeSites.route(
                id = "safe",
                addresses = listOf("https://safe.test", "https://safe-two.test"),
                signIns = listOf(FakeSites.signIn(*fields.toTypedArray())),
            )
            val server = server(FakeSites.account(CatalogSite("safe", "Safe Bay", listOf(route)), saved = fields))
            showThings(server.sitesPresenter(), openId = "safe", isOneForm = true) {
                enter("priority", "HIGH")
                awaitForm().onSave()
                await { it.open == null }
                openId = "safe"
                enter("address", "https://safe-two.test")
                enter("username", "kim")
                enter("password", "pass")
                awaitForm().onSave()
                awaitForm { it.errorCount > 0 }.row("pin").error shouldBe "Enter it again for this address"
            }
            server.saved("safe").credentials shouldBe emptyMap()
        }

        test("spaces are a part of a password, but not of a key") {
            val server = server(twin, FakeSites.account(FakeSites.nordzb))
            showThings(server.sitesPresenter(), openId = "twin-html", isOneForm = true) {
                enter("username", " kim ")
                enter("password", " pass word ")
                awaitForm().onSave()
                await { it.open == null }
                openId = "nordzb"
                enter("key", " abc ")
                awaitForm().onSave()
                await { openId == null }
            }
            server.saved("twin-html").credentials shouldBe mapOf("USERNAME" to "kim", "PASSWORD" to " pass word ")
            server.saved("nordzb").credentials shouldBe mapOf("API_KEY" to "abc")
        }

        test("nothing that is saved disappears with another address without telling") {
            val server = server(FakeSites.account(open, saved = listOf(SiteCredential.API_KEY)))
            showThings(server.sitesPresenter(), openId = "open", isOneForm = true) {
                enter("address", "other")
                enter("other-address", "https://open-two.test")
                awaitForm().onSave()
                val form = awaitForm { it.errorCount > 0 }
                form.row("key").error shouldBe "Enter it again for this address, or remove it"
                form.row("key").onEdit(SettingInput.Default)
                awaitForm { it.row("key").error == null }.onSave()
                await { openId == null }
            }
            server.saved("open").credentials shouldBe mapOf("API_KEY" to "")
        }

        test("a site that can't work anymore stands out") {
            val wall = FakeSites.account(FakeSites.wall)
            showThings(server(wall).sitesPresenter()) {
                val item = await { it.items != null }.item("wall")
                item.state shouldBe ThingState.WARNING
                item.text shouldBe "The site only lets browsers in."
            }
        }

        test("there is one warning without https, although the server has its own") {
            val route = FakeSites.plain.routes.single()
            val info = FakeSites.account(FakeSites.plain).run {
                ReleaseProviderInfo(
                    id = id,
                    name = name,
                    protocol = protocol,
                    addresses = addresses,
                    settings = settings,
                    route = route,
                    siteId = siteId,
                    savedFields = savedFields,
                    warning = "The account is sent without encryption.",
                )
            }
            showThings(server(info).sitesPresenter(), openId = "plain", isOneForm = true) {
                val page = awaitPage()
                page.warning.shouldBeNull()
                page.form
                    ?.rows
                    ?.count { it.control is SettingControl.Info } shouldBe 1
            }
        }

        test("a site that somebody else has removed leads back to the list") {
            listOf<suspend ShownThings.() -> Unit>(
                { awaitForm().onSave() },
                { awaitForm().onTest.shouldNotBeNull().invoke() },
            ).forEach { press ->
                val server = server(twin)
                showThings(server.sitesPresenter(), openId = "twin-html", isOneForm = true) {
                    enter("password", "new")
                    server.answer(SITES, ReleaseProvidersResponse(listOf(FakeSites.account(FakeSites.bay))))
                    server.missing += "$SITES/twin-html/check"
                    press()
                    await { openId == null && it.feedback != null }.feedback?.text shouldBe "This site no longer exists."
                    await { things -> things.items?.map { it.id } == listOf("bay") }
                }
            }
        }

        test("a removal says why it takes long, and doesn't close another site") {
            val server = server(FakeSites.account(FakeSites.bay), twin)
            val gate = CompletableDeferred<String>()
            showThings(server.sitesPresenter(), openId = "bay", isOneForm = true) {
                awaitPage().actions.run("remove")
                server.bodies["$SITES/bay"] = { gate.await() }
                confirm()
                awaitPage { it.question?.isBusy == true }.question?.busyText.orEmpty() shouldContain "90 seconds"
                openId = "twin-html"
                enter("username", "kim")
                awaitPage().question.shouldBeNull()
                gate.complete("")
                await { it.feedback != null }.feedback?.text shouldBe "Amber Bay was removed"
                openId shouldBe "twin-html"
                (awaitForm().row("username").control as SettingControl.Secret).entered shouldBe "kim"
            }
        }

        test("a sign-in that the site refuses is called what it is") {
            fun status(problem: ProviderProblem) = ReleaseProviderStatus(problem, failedAt = Instant.fromEpochSeconds(1_700_000_000))
            val server = server(
                FakeSites.account(FakeSites.nordzb, status = status(ProviderProblem.LOGIN_REFUSED)),
                FakeSites.account(FakeSites.kindred, status = status(ProviderProblem.LOGIN_REFUSED)),
                FakeSites.account(FakeSites.bay, status = status(ProviderProblem.LOGIN_REFUSED)),
            )
            showThings(server.sitesPresenter()) {
                val things = await { it.items != null }
                things.item("nordzb").text shouldBe "The site refused the API key"
                things.item("kindred").text shouldBe "The site refused the cookies or CSRF token"
                things.item("bay").text shouldBe "The site refused the sign-in"
            }
        }
    })
