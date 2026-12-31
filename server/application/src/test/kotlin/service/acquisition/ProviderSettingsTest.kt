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
package anystream.service.acquisition

import anystream.acquisition.SecretStore
import anystream.acquisition.automation.ClockCheck
import anystream.acquisition.provider.BuiltInReleaseProviders
import anystream.acquisition.provider.DownloadSource
import anystream.acquisition.provider.StoredReleaseProviders
import anystream.db.ReleaseProviderDao
import anystream.db.bindTestDatabase
import anystream.models.ProviderProblem
import anystream.models.ReleaseProviderId
import anystream.models.SearchCategory
import anystream.models.api.NewReleaseProviderBody
import anystream.models.api.ReleaseProviderBody
import anystream.models.api.ReleaseProviderSettings
import anystream.models.api.SeedingGoalSettings
import anystream.models.api.SiteCatalog
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.Url
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import kotlin.time.Clock

private const val KEY = "right key 123"
private const val NO_RESULTS = """<?xml version="1.0"?><rss version="2.0"><channel><title>Site</title></channel></rss>"""
private const val REFUSED = """<?xml version="1.0"?><error code="100" description="Incorrect user credentials"/>"""

private object ProviderSecrets : SecretStore {
    override fun encrypt(text: String): String = text.reversed()

    override fun decrypt(text: String): String? = text.reversed().takeIf { it != "other server" }
}

class ProviderSettingsTest :
    FunSpec({
        val db by bindTestDatabase()
        val nyaa = ReleaseProviderId("nyaa")
        val nzbgeek = ReleaseProviderId("nzbgeek")
        val hidden = mutableSetOf<String>()
        val urls = mutableListOf<Url>()

        /** A server that has just started. */
        fun settings(): ProviderSettings {
            hidden.clear()
            urls.clear()
            val engine = MockEngine { request ->
                urls += request.url
                respond(if (request.url.parameters["apikey"] == KEY) NO_RESULTS else REFUSED)
            }
            val factory = BuiltInReleaseProviders(engine, { DownloadSource.ofNzbFile(byteArrayOf()) }, { false }, ClockCheck(Clock.System))
            val dao = ReleaseProviderDao(db)
            val providers = StoredReleaseProviders(dao, factory, ProviderSecrets, hidden::add, Clock.System)
            return ProviderSettings(dao, factory, providers)
        }

        fun body(
            key: String? = null,
            address: String? = null,
            isEnabled: Boolean = true,
        ) = ReleaseProviderBody(ReleaseProviderSettings(isEnabled = isEnabled, address = address), key)

        /** Like an older app, which has all sites and doesn't know accounts. */
        suspend fun ProviderSettings.save(
            id: ReleaseProviderId,
            body: ReleaseProviderBody,
        ) = update(id, body, isOlderApp = true)

        suspend fun ProviderSettings.findOldProblem(
            id: ReleaseProviderId,
            body: ReleaseProviderBody,
        ) = findProblem(id, body, isOlderApp = true)

        suspend fun ProviderSettings.checkOld(
            id: ReleaseProviderId,
            body: ReleaseProviderBody,
        ) = check(id, body, isOlderApp = true)

        test("only what somebody has added is there, also when it's off") {
            val settings = settings()
            settings.findAll().shouldBeEmpty()
            listOf(nyaa, nzbgeek).forEach { settings.save(it, body(isEnabled = false)) }
            val sites = settings.findAll()
            sites.none { it.settings.isEnabled || it.hasKey } shouldBe true
            sites.map { it.id } shouldBe listOf(nyaa, nzbgeek)
            sites.single { it.id == nyaa }.run {
                name shouldBe "Nyaa"
                route?.id shouldBe "nyaa"
                categories shouldContain SearchCategory.ANIME.name
                addresses.first() shouldBe "https://nyaa.si"
            }
            sites.flatMap { it.categories }.all { name -> SearchCategory.entries.any { it.name == name } } shouldBe true
            urls.shouldBeEmpty()
        }

        test("settings are stored as they were entered") {
            val settings = settings()
            val entered = ReleaseProviderSettings(
                isEnabled = true,
                address = " https://mirror.test/path/ ",
                priority = 5,
                minimumSeeders = 3,
                seedingGoal = SeedingGoalSettings(1.5, 60, needsBoth = true),
                packSeedingGoal = SeedingGoalSettings(minutes = 0),
                multiLanguages = listOf("DEU", "eng", "eng"),
                searchLimit = 100,
                downloadLimit = 10,
            )
            val body = ReleaseProviderBody(entered, key = "ignored")
            settings.findOldProblem(nyaa, body).shouldBeNull()
            val saved = settings.save(nyaa, body).shouldNotBeNull()
            saved.settings shouldBe ReleaseProviderSettings(
                isEnabled = true,
                address = "https://mirror.test/path",
                priority = 5,
                minimumSeeders = 3,
                seedingGoal = SeedingGoalSettings(1.5, 60, needsBoth = true),
                packSeedingGoal = SeedingGoalSettings(minutes = 0),
                multiLanguages = listOf("deu", "eng"),
                searchLimit = 100,
                downloadLimit = 10,
            )
            // It doesn't have accounts.
            saved.hasKey shouldBe false
            settings.findAll().single { it.id == nyaa } shouldBe saved
            settings.save(nyaa, body(address = "https://nyaa.si/"))?.settings shouldBe ReleaseProviderSettings(isEnabled = true)
        }

        test("a key is hidden, stays with its address and is never shown") {
            val settings = settings()
            settings.findOldProblem(nzbgeek, body()).shouldNotBeNull()
            settings.findOldProblem(nzbgeek, body(isEnabled = false)).shouldBeNull()
            settings.findOldProblem(nzbgeek, body(" $KEY ")).shouldBeNull()
            val saved = settings.save(nzbgeek, body(" $KEY ")).shouldNotBeNull()
            saved.hasKey shouldBe true
            hidden shouldBe setOf(KEY)
            Json.encodeToString(settings.findAll()).let {
                it shouldNotContain KEY
                it shouldNotContain KEY.reversed()
            }

            settings.findOldProblem(nzbgeek, body()).shouldBeNull()
            settings.findOldProblem(nzbgeek, body(address = "https://api.nzbgeek.info/")).shouldBeNull()
            listOf("https://other.test", "http://api.nzbgeek.info", "https://api.nzbgeek.info:8443").forEach {
                withClue(it) {
                    settings.findOldProblem(nzbgeek, body(address = it)).shouldNotBeNull()
                    settings.findOldProblem(nzbgeek, body(KEY, address = it)).shouldBeNull()
                    // Even when nobody asked for problems before.
                    settings.checkOld(nzbgeek, body(address = it))?.problem shouldBe ProviderProblem.LOGIN_REFUSED
                }
            }
            urls.shouldBeEmpty()
            settings.save(nzbgeek, body())?.hasKey shouldBe true
            settings.save(nzbgeek, body(key = "", isEnabled = false))?.hasKey shouldBe false

            settings.save(nzbgeek, body(KEY))
            settings().start()
            hidden shouldBe setOf(KEY)
            urls.shouldBeEmpty()
        }

        test("a key of another server has to be entered again") {
            val settings = settings()
            settings.save(nzbgeek, body("other server"))
            settings.findAll().single { it.id == nzbgeek }.run {
                hasKey shouldBe true
                isKeyUnreadable shouldBe true
                status.problem shouldBe ProviderProblem.LOGIN_REFUSED
            }
            settings.findOldProblem(nzbgeek, body()).shouldNotBeNull()
        }

        test("settings are tried without saving them") {
            val settings = settings()
            settings.checkOld(nzbgeek, body(KEY))?.isWorking shouldBe true
            settings.findAll().shouldBeEmpty()
            settings.checkOld(nzbgeek, body("wrong key"))?.problem shouldBe ProviderProblem.LOGIN_REFUSED
            hidden shouldBe setOf(KEY, "wrong key")
        }

        test("wrong values have a text, and unknown sites nothing") {
            val settings = settings()
            listOf(
                ReleaseProviderSettings(address = "nyaa.si"),
                ReleaseProviderSettings(address = "ftp://nyaa.si"),
                ReleaseProviderSettings(address = "https://a:b@nyaa.si"),
                ReleaseProviderSettings(address = "https://nyaa.si/?key=a"),
                ReleaseProviderSettings(address = "https://nyaa.si/a b"),
                ReleaseProviderSettings(address = "https://nyaa.si/${"a".repeat(2000)}"),
                ReleaseProviderSettings(priority = 0),
                ReleaseProviderSettings(priority = 101),
                ReleaseProviderSettings(minimumSeeders = -1),
                ReleaseProviderSettings(seedingGoal = SeedingGoalSettings(ratio = -1.0)),
                ReleaseProviderSettings(packSeedingGoal = SeedingGoalSettings(ratio = Double.NaN)),
                ReleaseProviderSettings(seedingGoal = SeedingGoalSettings(minutes = -1)),
                ReleaseProviderSettings(searchLimit = 0),
                ReleaseProviderSettings(downloadLimit = -1),
                ReleaseProviderSettings(multiLanguages = listOf("german")),
            ).forEach { withClue(it) { settings.findOldProblem(nyaa, ReleaseProviderBody(it)).shouldNotBeNull() } }
            val unknown = ReleaseProviderId("unknown")
            settings.save(unknown, body()).shouldBeNull()
            settings.checkOld(unknown, body()).shouldBeNull()
        }

        test("an app that knows accounts only changes those that are there") {
            val settings = settings()
            settings.update(nyaa, body()).shouldBeNull()
            settings.check(nyaa, body()).shouldBeNull()
            settings.findAll().shouldBeEmpty()
            settings.add(NewReleaseProviderBody("nyaa", ReleaseProviderSettings())).shouldNotBeNull().id shouldBe nyaa
            settings.update(nyaa, body())?.settings?.isEnabled shouldBe true
            settings.remove(nyaa) shouldBe true
            settings.remove(nyaa) shouldBe false
            settings.update(nyaa, body()).shouldBeNull()
            settings.findAll().shouldBeEmpty()
        }

        test("an older app keeps what it doesn't know") {
            val settings = settings()
            val entered = ReleaseProviderSettings(name = "Mine", userAgent = "Browser/1", allowsThanks = true, thanksComment = "Thanks!")
            val added = settings
                .add(NewReleaseProviderBody("letseed", entered, mapOf("COOKIES" to "Cookie: uid=1; pass=hidden-cookie")))
                .shouldNotBeNull()
            added.savedFields shouldBe listOf("COOKIES")
            added.needsKey shouldBe false
            hidden shouldContain "hidden-cookie"
            settings.save(added.id, body())?.run {
                name shouldBe "Mine"
                savedFields shouldBe listOf("COOKIES")
                this.settings.run {
                    isEnabled shouldBe true
                    userAgent shouldBe "Browser/1"
                    allowsThanks shouldBe true
                    thanksComment shouldBe "Thanks!"
                }
            }
            // Others say it when something is gone.
            settings.update(added.id, body())?.run {
                name shouldBe "LetSeed"
                this.settings.allowsThanks shouldBe false
            }
        }

        test("each way to sign in is enough, and each field is kept until another one is entered") {
            val settings = settings()

            fun new(
                vararg fields: Pair<String, String>,
                address: String? = null,
            ) = NewReleaseProviderBody("letseed", ReleaseProviderSettings(isEnabled = true, address = address), fields.toMap())
            settings.findProblem(new()) shouldBe "Enter your account at LetSeed"
            settings.findProblem(new("USERNAME" to "someone")).shouldNotBeNull()
            settings.findProblem(new("USERNAME" to "someone", "PASSWORD" to "hidden-word")).shouldBeNull()
            settings.findProblem(new("COOKIES" to "uid=1")).shouldBeNull()
            settings.findProblem(new("COOKIES" to "uid=1\r\nHost: other")).shouldNotBeNull()
            settings.findProblem(new("COOKIES" to "uid=\u00fc")).shouldNotBeNull()
            settings.findProblem(new("COOKIES" to "a".repeat(9000))).shouldNotBeNull()
            settings.findProblem(new("COLOR" to "red")) shouldBe "One of the fields isn't known"
            settings.findProblem(new("COOKIES" to "uid=1", address = "http://example.i2p")).shouldNotBeNull()
            settings.findProblem(NewReleaseProviderBody("hdturk", ReleaseProviderSettings(isEnabled = true))) shouldBe
                "Enter the cookies and CSRF token of your account at HDTurk"
            listOf("unknown", "postman").forEach {
                withClue(it) { settings.findProblem(NewReleaseProviderBody(it, ReleaseProviderSettings())).shouldNotBeNull() }
            }

            // What the site doesn't use isn't stored.
            val site = settings.add(new("USERNAME" to "someone", "PASSWORD" to "hidden-word", "API_KEY" to "a key")).shouldNotBeNull()
            site.savedFields shouldBe listOf("USERNAME", "PASSWORD")
            site.route?.signIns?.size shouldBe 2

            fun change(
                vararg fields: Pair<String, String>,
                address: String? = null,
                isEnabled: Boolean = true,
            ) = ReleaseProviderBody(
                ReleaseProviderSettings(isEnabled = isEnabled, address = address),
                credentials = fields.toMap(),
            )
            settings.findProblem(site.id, change("PASSWORD" to "")).shouldNotBeNull()
            settings.findProblem(site.id, change("PASSWORD" to "another-word")).shouldBeNull()
            settings.update(site.id, change("PASSWORD" to "", "COOKIES" to "uid=1"))?.savedFields shouldBe listOf("USERNAME", "COOKIES")

            // All of it has to be entered again for another address, also while the site is off.
            val other = "https://other.test"
            settings.findProblem(site.id, change(address = other, isEnabled = false)) shouldBe
                "Enter the account again, as the present one is only for the present address"
            settings.findProblem(site.id, change("COOKIES" to "uid=2", address = other)).shouldNotBeNull()
            settings.findProblem(site.id, change("COOKIES" to "uid=2", "USERNAME" to "", address = other)).shouldBeNull()
            // Whoever doesn't ask before doesn't take it along either.
            settings.update(site.id, change(address = other, isEnabled = false))?.savedFields shouldBe emptyList()
            urls.shouldBeEmpty()
        }

        test("only a password keeps its spaces") {
            val settings = settings()
            val account = mapOf("USERNAME" to " someone ", "PASSWORD" to " hidden-word ")
            settings
                .add(NewReleaseProviderBody("letseed", ReleaseProviderSettings(isEnabled = true), account))
                .shouldNotBeNull()
                .savedFields shouldBe listOf("USERNAME", "PASSWORD")
            hidden shouldContain " hidden-word "
            hidden shouldContain "someone"
        }

        test("an account has to be entered again when the site has moved") {
            val settings = settings()
            settings.save(nzbgeek, body(KEY)).shouldNotBeNull().run {
                hasKey shouldBe true
                warning.shouldBeNull()
            }
            db.execute("UPDATE release_provider SET credentials_origin = 'https://old.test:443'")
            settings.findAll().single().run {
                hasKey shouldBe false
                savedFields.shouldBeEmpty()
                warning.shouldNotBeNull() shouldContain "another address"
            }
            settings.findProblem(nzbgeek, body()).shouldNotBeNull() shouldContain "another address"
            settings.check(nzbgeek, body())?.problem shouldBe ProviderProblem.LOGIN_REFUSED
            settings.findProblem(nzbgeek, body(isEnabled = false)).shouldBeNull()
            settings.update(nzbgeek, body(isEnabled = false))?.hasKey shouldBe false
            urls.shouldBeEmpty()

            settings.findProblem(nzbgeek, body(KEY)).shouldBeNull()
            settings.update(nzbgeek, body(KEY)).shouldNotBeNull().run {
                hasKey shouldBe true
                warning.shouldBeNull()
            }
            settings.check(nzbgeek, body())?.isWorking shouldBe true
        }

        test("two accounts of a site have their own names and keys") {
            val settings = settings()

            fun new(
                key: String,
                name: String? = null,
            ) = NewReleaseProviderBody("nzbgeek", ReleaseProviderSettings(isEnabled = true, name = name), mapOf("API_KEY" to key))
            settings.check(new(KEY))?.isWorking shouldBe true
            settings.findAll().shouldBeEmpty()
            val accounts = coroutineScope { listOf(KEY, "second key").map { async { settings.add(new(it)) } }.awaitAll().filterNotNull() }
            accounts.map { it.id }.toSet().size shouldBe 2
            accounts.count { it.id == nzbgeek } shouldBe 1
            settings.findAll().map { it.name } shouldBe listOf("NZBgeek", "NZBgeek 2")
            settings.findAll().all { it.siteId == "nzbgeek" && it.route?.id == "nzbgeek" && it.hasKey } shouldBe true

            // A test of a third one is none of the two.
            settings.check(new("third key"))?.problem shouldBe ProviderProblem.LOGIN_REFUSED
            settings.findAll().none { it.status.problem != null } shouldBe true

            settings.remove(nzbgeek) shouldBe true
            settings.findAll().single().run {
                id shouldBe accounts.single { it.id != nzbgeek }.id
                name shouldBe "NZBgeek"
            }
            settings.add(new(KEY, " Mine "))?.run {
                id shouldBe nzbgeek
                name shouldBe "Mine"
            }
        }

        test("whoever enters an account for an address without encryption is warned") {
            val settings = settings()

            fun new(
                routeId: String,
                address: String?,
                vararg fields: Pair<String, String>,
            ) = NewReleaseProviderBody(routeId, ReleaseProviderSettings(address = address), fields.toMap())
            settings.check(new("nzbgeek", "http://api.nzbgeek.info", "API_KEY" to KEY)).shouldNotBeNull().run {
                isWorking shouldBe true
                warning.shouldNotBeNull() shouldContain "http://"
            }
            // It's never changed to another one by itself.
            urls.map { it.protocol.name }.toSet() shouldBe setOf("http")
            settings.check(new("nzbgeek", null, "API_KEY" to KEY))?.warning.shouldBeNull()
            settings.add(new("nyaa", "http://nyaa.si"))?.warning.shouldBeNull()
            settings.add(new("nzbgeek", "http://api.nzbgeek.info", "API_KEY" to KEY))?.warning.shouldNotBeNull()
            settings.findAll().count { it.warning != null } shouldBe 1
        }

        test("thanks are only allowed where they are needed, with their comment") {
            val settings = settings()

            fun new(
                routeId: String,
                comment: String? = null,
            ) = NewReleaseProviderBody(routeId, ReleaseProviderSettings(allowsThanks = true, thanksComment = comment))
            settings.add(new("nyaa"))?.settings?.allowsThanks shouldBe false
            settings.add(new("letseed"))?.run {
                route?.needsThanks shouldBe true
                this.settings.allowsThanks shouldBe true
            }
            val catalog = Json.decodeFromString<SiteCatalog>(settings.findCatalogJson("en"))
            val withComment = catalog.sites.flatMap { it.routes }.first { it.needsThanksComment }
            settings.findProblem(new(withComment.id)).shouldNotBeNull()
            settings.findProblem(new(withComment.id, "Thank you")).shouldBeNull()
        }

        test("a site that the server doesn't know anymore can only be removed") {
            val settings = settings()
            settings.save(nyaa, body())
            db.execute("UPDATE release_provider SET route_id = 'gone-site'")
            settings.findAll().single().run {
                isGone shouldBe true
                route.shouldBeNull()
                name shouldBe "gone-site"
            }
            checkReleaseProviders(settings.findAll()).single().message shouldContain "Remove it"
            settings.update(nyaa, body()).shouldBeNull()
            settings.save(nyaa, body()).shouldBeNull()
            settings.remove(nyaa) shouldBe true
        }

        test("the catalog has everything that can be added and is small") {
            val settings = settings()
            val catalog = Json.decodeFromString<SiteCatalog>(settings.findCatalogJson("en"))
            catalog.sites.flatMap { it.routes }.size shouldBeGreaterThan 600
            catalog.sites.none { site -> site.routes.any { it.addresses.isEmpty() } } shouldBe true
            val compressed = ByteArrayOutputStream().also { out ->
                GZIPOutputStream(out).use { it.write(settings.findCatalogJson("en").encodeToByteArray()) }
            }
            compressed.size() shouldBeLessThan 64 * 1024
            settings.findCatalogJson("en") shouldBeSameInstanceAs settings.findCatalogJson("en")
            Json.decodeFromString<SiteCatalog>(settings.findCatalogJson("sv")).language shouldBe "sv"
            urls.shouldBeEmpty()
        }
    })
