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
import anystream.models.api.ReleaseProviderBody
import anystream.models.api.ReleaseProviderSettings
import anystream.models.api.SeedingGoalSettings
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.Url
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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
            return ProviderSettings(dao, factory, providers, ProviderSecrets, hidden::add)
        }

        fun body(
            key: String? = null,
            address: String? = null,
            isEnabled: Boolean = true,
        ) = ReleaseProviderBody(ReleaseProviderSettings(isEnabled = isEnabled, address = address), key)

        test("everything is off and known before anybody sets it up") {
            val sites = settings().findAll()
            sites.none { it.settings.isEnabled || it.hasKey } shouldBe true
            sites.single { it.id == nyaa }.run {
                name shouldBe "Nyaa"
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
            settings.findProblem(nyaa, body).shouldBeNull()
            val saved = settings.update(nyaa, body).shouldNotBeNull()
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
            settings.update(nyaa, body(address = "https://nyaa.si/"))?.settings shouldBe ReleaseProviderSettings(isEnabled = true)
        }

        test("a key is hidden, stays with its address and is never shown") {
            val settings = settings()
            settings.findProblem(nzbgeek, body()).shouldNotBeNull()
            settings.findProblem(nzbgeek, body(isEnabled = false)).shouldBeNull()
            settings.findProblem(nzbgeek, body(" $KEY ")).shouldBeNull()
            val saved = settings.update(nzbgeek, body(" $KEY ")).shouldNotBeNull()
            saved.hasKey shouldBe true
            hidden shouldBe setOf(KEY)
            Json.encodeToString(settings.findAll()).let {
                it shouldNotContain KEY
                it shouldNotContain KEY.reversed()
            }

            settings.findProblem(nzbgeek, body()).shouldBeNull()
            settings.findProblem(nzbgeek, body(address = "https://api.nzbgeek.info/")).shouldBeNull()
            listOf("https://other.test", "http://api.nzbgeek.info", "https://api.nzbgeek.info:8443").forEach {
                withClue(it) {
                    settings.findProblem(nzbgeek, body(address = it)).shouldNotBeNull()
                    settings.findProblem(nzbgeek, body(KEY, address = it)).shouldBeNull()
                    // Even when nobody asked for problems before.
                    settings.check(nzbgeek, body(address = it))?.problem shouldBe ProviderProblem.LOGIN_REFUSED
                }
            }
            urls.shouldBeEmpty()
            settings.update(nzbgeek, body())?.hasKey shouldBe true
            settings.update(nzbgeek, body(key = "", isEnabled = false))?.hasKey shouldBe false

            settings.update(nzbgeek, body(KEY))
            settings().start()
            hidden shouldBe setOf(KEY)
            urls.shouldBeEmpty()
        }

        test("a key of another server has to be entered again") {
            val settings = settings()
            settings.update(nzbgeek, body("other server"))
            settings.findAll().single { it.id == nzbgeek }.run {
                hasKey shouldBe true
                isKeyUnreadable shouldBe true
                status.problem shouldBe ProviderProblem.LOGIN_REFUSED
            }
            settings.findProblem(nzbgeek, body()).shouldNotBeNull()
        }

        test("settings are tried without saving them") {
            val settings = settings()
            settings.check(nzbgeek, body(KEY))?.isWorking shouldBe true
            settings.findAll().single { it.id == nzbgeek }.hasKey shouldBe false
            settings.check(nzbgeek, body("wrong key"))?.problem shouldBe ProviderProblem.LOGIN_REFUSED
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
            ).forEach { withClue(it) { settings.findProblem(nyaa, ReleaseProviderBody(it)).shouldNotBeNull() } }
            val unknown = ReleaseProviderId("unknown")
            settings.update(unknown, body()).shouldBeNull()
            settings.check(unknown, body()).shouldBeNull()
        }
    })
