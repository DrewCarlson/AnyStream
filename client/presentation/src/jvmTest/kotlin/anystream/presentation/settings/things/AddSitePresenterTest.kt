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

import anystream.client.json
import anystream.models.ProviderProblem
import anystream.models.api.CatalogSite
import anystream.models.api.NewReleaseProviderBody
import anystream.models.api.ReleaseProviderCheck
import anystream.models.api.ReleaseProviderInfo
import anystream.models.api.ReleaseProvidersResponse
import anystream.models.api.SettingActionResult
import anystream.models.api.SiteCatalog
import anystream.models.api.SiteCredential
import anystream.presentation.FakeServer
import anystream.presentation.settings.pages.SettingControl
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

private const val CATALOG = "$SITES/catalog"
private const val CHECK = "$SITES/check"

class AddSitePresenterTest :
    FunSpec({
        /** @param added is there after the first one was added. */
        fun server(
            added: ReleaseProviderInfo = FakeSites.account(FakeSites.bay),
            present: List<ReleaseProviderInfo> = emptyList(),
            catalog: SiteCatalog = FakeSites.catalog,
        ) = FakeServer().apply {
            answer(CATALOG, catalog)
            answer(CHECK, ReleaseProviderCheck(isWorking = true, resultCount = 5))
            bodies[SITES] = {
                val isPosted = requests.any { it.method == HttpMethod.Post && it.url.encodedPath == SITES }
                if (requests.last().method == HttpMethod.Post) {
                    json.encodeToString(added)
                } else {
                    json.encodeToString(ReleaseProvidersResponse(if (isPosted) present + added else present))
                }
            }
        }

        fun FakeServer.posted(): NewReleaseProviderBody = sent<NewReleaseProviderBody>(HttpMethod.Post, SITES).single()

        suspend fun ShownThings.awaitAdding(isExpected: (AddSiteModel) -> Boolean = { true }): AddSiteModel =
            await { it.addSite?.let(isExpected) == true }.addSite.shouldNotBeNull()

        suspend fun ShownThings.choose(id: String) {
            val sites = awaitAdding { model ->
                model.search.sites
                    .orEmpty()
                    .any { it.id == id }
            }.search.sites.orEmpty()
            sites
                .first { it.id == id }
                .onChoose
                .shouldNotBeNull()
                .invoke()
        }

        suspend fun ShownThings.awaitNew(isExpected: (StepsModel) -> Boolean = { true }): StepsModel =
            awaitAdding { it.form?.let(isExpected) == true }.form.shouldNotBeNull()

        suspend fun ShownThings.enterNew(
            id: String,
            value: String,
        ) {
            val before = awaitNew { new -> new.form.rows.any { it.id == id } }.form
            before.row(id).onEdit(SettingInput.Values(value))
            awaitNew { it.form !== before }
        }

        test("a site is found by its name and added") {
            val server = server()
            showThings(server.sitesPresenter()) {
                await { it.add != null }.add.shouldNotBeNull().onRun()
                val start = awaitAdding { it.search.sites != null }
                start.form.shouldBeNull()
                start.search.sites
                    .orEmpty()
                    .map { it.name } shouldContainExactly
                    listOf("Amber Bay", "Kindred", "Nordzb", "Plainfield", "Twin Harbor", "High Wall")
                start.search.onTextChange("amberb")
                val found = awaitAdding { it.search.sites?.size == 1 }
                    .search.sites
                    .orEmpty()
                    .single()
                found.text shouldBe "Torrents · Movies, shows"
                found.languages shouldBe "English"
                found.account shouldBe "No account"
                found.added.shouldBeNull()
                choose("bay")
                val new = awaitNew()
                new.title shouldBe "Add Amber Bay"
                new.mainText shouldBe "Add site"
                new.isUnsaved shouldBe false
                new.form.rows.map { it.id } shouldContainExactly listOf("address", "name")
                new.form.onSave()
                val things = await { openId == null && it.items?.size == 1 && it.feedback != null }
                things.feedback?.text shouldBe "Amber Bay was added."
                things.addSite.shouldBeNull()
            }
            val body = server.posted()
            body.routeId shouldBe "bay"
            body.credentials shouldBe emptyMap()
            body.settings.isEnabled shouldBe true
            body.settings.address.shouldBeNull()
            body.settings.name.shouldBeNull()
        }

        test("going back leads to the same list, and the catalog is only loaded once") {
            val server = server()
            showThings(server.sitesPresenter(), openId = NEW_THING) {
                awaitAdding { it.search.sites != null }.search.onTextChange("nord")
                choose("nordzb")
                enterNew("key", "s3cret")
                val new = awaitNew { it.isUnsaved }
                await().toString() shouldNotContain "s3cret"
                new.onBack.shouldNotBeNull().invoke()
                awaitAdding { it.form == null }.search.text shouldBe "nord"
                choose("nordzb")
                // What was entered is forgotten.
                awaitNew().isUnsaved shouldBe false
                awaitAdding().onClose()
                await { openId == null && it.addSite == null }
                openId = NEW_THING
                awaitAdding { it.search.sites != null }.search.text shouldBe ""
            }
            server.count(HttpMethod.Get, CATALOG) shouldBe 1
            server.count(HttpMethod.Post, SITES) shouldBe 0
        }

        test("a second account is possible") {
            val present = listOf(FakeSites.account(FakeSites.nordzb))
            val server = server(FakeSites.account(FakeSites.nordzb, id = "2", name = "Nordzb 2"), present)
            showThings(server.sitesPresenter(), openId = NEW_THING) {
                val sites = awaitAdding { it.search.sites != null }.search.sites.orEmpty()
                sites.first { it.id == "nordzb" }.added shouldBe "Added"
                choose("nordzb")
                (awaitNew().form.row("name").control as SettingControl.Text).example shouldBe "Nordzb 2"
                awaitNew().form.onSave()
                awaitNew { it.form.errorCount > 0 }.form.row("key").error shouldBe "Enter the API key."
                enterNew("key", " abc ")
                enterNew("name", "Kim")
                awaitNew().form.onSave()
                await { it.items?.size == 2 }
            }
            server.posted().credentials shouldBe mapOf("API_KEY" to "abc")
            server.posted().settings.name shouldBe "Kim"
        }

        test("each connection has its own ways to sign in and addresses") {
            val server = server(FakeSites.account(FakeSites.twin))
            showThings(server.sitesPresenter(), openId = NEW_THING) {
                choose("twin")
                val api = awaitNew().form
                api.rows.map { it.id } shouldContainExactly listOf("connection", "key", "passkey", "address.twin-api", "name")
                (api.row("connection").control as SettingControl.Choice).examples["twin-html"] shouldBe
                    "Torrents · Movies, shows · Needs an account: username and password, or cookies"
                enterNew("key", "of the other")
                enterNew("connection", "twin-html")
                val html = awaitNew { new -> new.form.rows.any { it.id == "username" } }.form
                html.rows.map { it.id } shouldContainExactly
                    listOf("connection", "sign-in.twin-html", "username", "password", "pin", "address.twin-html", "name")
                enterNew("sign-in.twin-html", "1")
                awaitNew { new -> new.form.rows.any { it.id == "cookies" } }.form.rows.map { it.id } shouldContain "user-agent"
                enterNew("cookies", "uid=1; pass=2")
                enterNew("user-agent", "Browser/1")
                enterNew("pin", "123456")
                enterNew("address.twin-html", "https://twin-mirror.test")
                awaitNew().form.onSave()
                await { openId == null }
            }
            val body = server.posted()
            body.routeId shouldBe "twin-html"
            body.credentials shouldBe mapOf("COOKIES" to "uid=1; pass=2", "PIN" to "123456")
            body.settings.userAgent shouldBe "Browser/1"
            body.settings.address shouldBe "https://twin-mirror.test"
        }

        test("a test that worked isn't repeated, and one that failed can be ignored") {
            val server = server(FakeSites.account(FakeSites.nordzb))
            showThings(server.sitesPresenter(), openId = NEW_THING) {
                choose("nordzb")
                enterNew("key", "good")
                awaitNew()
                    .form.onTest
                    .shouldNotBeNull()
                    .invoke()
                awaitNew { it.form.testResult != null }.form.testResult shouldBe SettingActionResult(true, "Nordzb works.")
                // Another name doesn't matter.
                enterNew("name", "Kim")
                server.answer(CHECK, ReleaseProviderCheck(isWorking = false, problem = ProviderProblem.LOGIN_REFUSED))
                enterNew("key", "bad")
                awaitNew().form.onSave()
                val refused = awaitNew { it.problem != null }
                refused.problem?.text shouldBe "The site refused the API key."
                refused.problem?.skipText shouldBe "Add anyway"
                server.count(HttpMethod.Post, SITES) shouldBe 0
                server.count(HttpMethod.Post, CHECK) shouldBe 2
                enterNew("key", "good")
                awaitNew().problem.shouldBeNull()
                awaitNew().onSkip.shouldBeNull()
                enterNew("key", "bad")
                awaitNew().form.onSave()
                awaitNew { it.onSkip != null }.onSkip.shouldNotBeNull().invoke()
                await { openId == null }
            }
            server.count(HttpMethod.Post, CHECK) shouldBe 3
            server.posted().credentials shouldBe mapOf("API_KEY" to "bad")
        }

        test("the same as was tested is added at once") {
            val server = server(FakeSites.account(FakeSites.nordzb))
            showThings(server.sitesPresenter(), openId = NEW_THING) {
                choose("nordzb")
                enterNew("key", "good")
                awaitNew()
                    .form.onTest
                    .shouldNotBeNull()
                    .invoke()
                awaitNew { it.form.testResult != null && !it.form.isBusy }
                enterNew("name", "Kim")
                awaitNew().form.onSave()
                await { openId == null }
            }
            server.count(HttpMethod.Post, CHECK) shouldBe 1
        }

        test("nothing is sent without https before somebody agrees") {
            val server = server(FakeSites.account(FakeSites.plain))
            server.answer(CHECK, ReleaseProviderCheck(isWorking = false, problem = ProviderProblem.UNREACHABLE))
            showThings(server.sitesPresenter(), openId = NEW_THING) {
                choose("plain")
                awaitNew().form.rows.map { it.id } shouldContain "not-encrypted"
                enterNew("username", "kim")
                enterNew("password", "pass")
                awaitNew().form.onSave()
                awaitNew { it.onSkip != null }.problem?.text.orEmpty() shouldContain "doesn't use https"
                server.count(HttpMethod.Post, CHECK) shouldBe 0
                awaitNew().onSkip?.invoke()
                val failed = awaitNew { it.problem?.text == "The site can't be reached." }
                server.count(HttpMethod.Post, SITES) shouldBe 0
                failed.onSkip.shouldNotBeNull().invoke()
                await { openId == null }
            }
            server.count(HttpMethod.Post, CHECK) shouldBe 1
            server.posted().credentials shouldBe mapOf("USERNAME" to "kim", "PASSWORD" to "pass")
        }

        test("an address with https needs no agreement") {
            showThings(server(FakeSites.account(FakeSites.plain)).sitesPresenter(), openId = NEW_THING) {
                choose("plain")
                enterNew("address", "other")
                awaitNew { new -> new.form.rows.any { it.id == "other-address" } }
                enterNew("other-address", "https://plain.test")
                awaitNew().form.rows.map { it.id } shouldNotContain "not-encrypted"
                enterNew("username", "kim")
                enterNew("password", "pass")
                awaitNew().form.onSave()
                await { openId == null }
            }
        }

        test("what the server explains is shown, and thanks are explained after adding") {
            val server = server(FakeSites.account(FakeSites.kindred))
            showThings(server.sitesPresenter(), openId = NEW_THING) {
                choose("kindred")
                enterNew("cookies", "uid=1")
                enterNew("csrf-token", "abc")
                server.answer(CHECK, "")
                server.bodies[CHECK] = { "This address isn't allowed" }
                server.statuses[CHECK] = HttpStatusCode.UnprocessableEntity
                awaitNew().form.onSave()
                val refused = awaitNew { it.problem != null }
                refused.problem?.text shouldBe "This address isn't allowed."
                refused.onSkip.shouldBeNull()
                server.statuses.remove(CHECK)
                server.answer(CHECK, ReleaseProviderCheck(isWorking = true))
                refused.form.onSave()
                await { it.feedback != null }.feedback?.text shouldBe
                    "Kindred was added. Allow thanks in its settings to download from it."
            }
        }

        test("sites that can't work say why, and others only appear when they're looked for") {
            showThings(server().sitesPresenter(), openId = NEW_THING) {
                val search = awaitAdding { it.search.sites != null }.search
                val wall = search.sites.orEmpty().last()
                wall.problem shouldBe "The site only lets browsers in."
                wall.onChoose.shouldBeNull()
                search.filters.map { it.id } shouldContainExactly listOf("protocol", "content", "language")
                search.onTextChange("tongari")
                val empty = awaitAdding { it.search.empty != null }.search
                empty.sites.orEmpty().shouldBeEmpty()
                empty.empty?.showAll shouldBe "Show 1 other site"
                empty.empty?.onShowAll?.invoke()
                awaitAdding {
                    it.search.sites
                        ?.singleOrNull()
                        ?.id == "tongari"
                }
                // Nobody finds it by accident.
                awaitAdding().search.onTextChange("velvet")
                awaitAdding { it.search.empty != null }
                    .search.empty
                    ?.onShowAll
                    .shouldBeNull()
                awaitAdding()
                    .search.filters
                    .first { it.id == "content" }
                    .onSelect("ADULT")
                awaitAdding {
                    it.search.sites
                        ?.singleOrNull()
                        ?.id == "velvet"
                }
            }
        }

        test("the search starts with the language of the server, which can be changed") {
            val catalog = SiteCatalog(FakeSites.catalog.sites, language = "fr")
            showThings(server(catalog = catalog).sitesPresenter(), openId = NEW_THING) {
                fun AddSiteModel.language() = search.filters.single { it.id == "language" }

                fun AddSiteModel.names() = search.sites?.map { it.name }

                val start = awaitAdding { it.search.sites != null }
                start.names() shouldBe listOf("Twin Harbor")
                start.language().selected shouldBe "fr"
                start.language().isChanged shouldBe false
                // Other filters don't bring it back or remove it.
                start.search.withoutAccount.onChange(true)
                val empty = awaitAdding { it.search.empty != null }
                empty.language().selected shouldBe "fr"
                empty.search.withoutAccount.onChange(false)
                awaitAdding { it.names() == listOf("Twin Harbor") }.language().onSelect("")
                val any = awaitAdding { it.search.sites?.size == 6 }
                any.language().selected shouldBe ""
                any.language().isChanged shouldBe true
                any.search.filters
                    .first { it.id == "content" }
                    .onSelect("ALL")
                awaitAdding { model -> model.search.filters.any { it.selected == "ALL" } }.language().selected shouldBe ""
            }
        }

        test("a site with unknown languages is found in every language") {
            val unknown = CatalogSite("unknown", "Unknown Cove", listOf(FakeSites.route("unknown", languages = emptyList())))
            val catalog = SiteCatalog(listOf(FakeSites.twin, unknown), language = "fr")
            showThings(server(catalog = catalog).sitesPresenter(), openId = NEW_THING) {
                val names = awaitAdding { it.search.sites != null }.search.sites?.map { it.name }
                names shouldBe listOf("Twin Harbor", "Unknown Cove")
            }
        }

        test("the only language of the sites can be removed as well") {
            val catalog = SiteCatalog(listOf(FakeSites.bay), language = "en")
            showThings(server(catalog = catalog).sitesPresenter(), openId = NEW_THING) {
                val filter = awaitAdding { it.search.sites != null }.search.filters.single { it.id == "language" }
                filter.selected shouldBe "en"
            }
        }

        test("a language that no site has isn't chosen") {
            val catalog = SiteCatalog(FakeSites.catalog.sites, language = "is")
            showThings(server(catalog = catalog).sitesPresenter(), openId = NEW_THING) {
                val search = awaitAdding { it.search.sites != null }.search
                search.sites?.size shouldBe 6
                search.filters.single { it.id == "language" }.selected shouldBe ""
            }
        }

        test("a catalog that couldn't be loaded can be tried again") {
            val server = server()
            server.statuses[CATALOG] = HttpStatusCode.InternalServerError
            showThings(server.sitesPresenter(), openId = NEW_THING) {
                val failed = awaitAdding { it.search.failure != null }.search
                failed.sites.shouldBeNull()
                failed.failure shouldBe "The sites couldn't be loaded. Try again."
                server.statuses.remove(CATALOG)
                failed.onRetry.shouldNotBeNull().invoke()
                awaitAdding { it.search.sites != null }.search.failure.shouldBeNull()
            }
        }

        test("a server without sites and without a catalog is an older one") {
            val server = server()
            server.missing += CATALOG
            showThings(server.sitesPresenter(), openId = NEW_THING) {
                val failed = awaitAdding { it.search.failure != null }.search
                failed.failure shouldBe "Update your server to add sites."
                failed.onRetry.shouldBeNull()
            }
        }

        test("only the first of many hundred sites are drawn") {
            showThings(server(catalog = FakeSites.many()).sitesPresenter(), openId = NEW_THING) {
                val search = awaitAdding { it.search.sites != null }.search
                search.sites?.size shouldBe 50
                search.moreText shouldBe "50 of 576 sites. Search to find more."
                search.onTextChange("site 001")
                val found = awaitAdding { it.search.sites?.size == 1 }.search
                found.moreText.shouldBeNull()
            }
        }

        test("a key that isn't necessary also needs an agreement without https") {
            val route = FakeSites.route("open", addresses = listOf("http://open.test"), optionalFields = listOf(SiteCredential.API_KEY))
            val open = CatalogSite("open", "Open Field", listOf(route))
            val server = server(FakeSites.account(open), catalog = SiteCatalog(listOf(open)))
            showThings(server.sitesPresenter(), openId = NEW_THING) {
                choose("open")
                awaitNew().form.rows.map { it.id } shouldNotContain "not-encrypted"
                enterNew("key", "s3cret")
                awaitNew().form.rows.map { it.id } shouldContain "not-encrypted"
                awaitNew().form.onSave()
                val warned = awaitNew { it.onSkip != null }
                server.count(HttpMethod.Post, CHECK) shouldBe 0
                warned.onSkip.shouldNotBeNull().invoke()
                await { openId == null }
            }
            server.posted().credentials shouldBe mapOf("API_KEY" to "s3cret")
        }

        test("a password keeps its spaces") {
            val server = server(FakeSites.account(FakeSites.twin, FakeSites.twin.routes.last()))
            showThings(server.sitesPresenter(), openId = NEW_THING) {
                choose("twin")
                enterNew("connection", "twin-html")
                enterNew("username", " kim ")
                enterNew("password", " pass ")
                awaitNew().form.onSave()
                await { openId == null }
            }
            server.posted().credentials shouldBe mapOf("USERNAME" to "kim", "PASSWORD" to " pass ")
        }

        test("a site that was added after closing leaves the open one as it is") {
            val nordzb = FakeSites.account(FakeSites.nordzb)
            listOf(true, false).forEach { isAdded ->
                val server = server(FakeSites.account(FakeSites.bay), listOf(nordzb))
                val gate = CompletableDeferred<ReleaseProviderCheck>()
                server.bodies[CHECK] = { json.encodeToString(gate.await()) }
                if (!isAdded) server.statuses[CHECK] = HttpStatusCode.UnprocessableEntity
                showThings(server.sitesPresenter(), openId = NEW_THING, isOneForm = true) {
                    choose("bay")
                    awaitNew().form.onSave()
                    awaitNew { it.form.isBusy }.onClose()
                    await { openId == null && it.addSite == null }
                    openId = "nordzb"
                    enter("key", "half")
                    gate.complete(ReleaseProviderCheck(isWorking = true))
                    val things = await { it.feedback != null }
                    if (isAdded) things.feedback?.text shouldBe "Amber Bay was added."
                    things.feedback?.isError shouldBe !isAdded
                    openId shouldBe "nordzb"
                    (awaitForm().row("key").control as SettingControl.Secret).entered shouldBe "half"
                }
                server.count(HttpMethod.Post, SITES) shouldBe if (isAdded) 1 else 0
            }
        }

        test("what was found is counted for screen readers") {
            showThings(server().sitesPresenter(), openId = NEW_THING) {
                val search = awaitAdding { it.search.sites != null }.search
                search.countText shouldBe "6 sites"
                search.onTextChange("amber")
                awaitAdding { it.search.countText == "1 site" }.search.onTextChange("nobody")
                awaitAdding { it.search.countText == "No sites found" }
            }
        }
    })
