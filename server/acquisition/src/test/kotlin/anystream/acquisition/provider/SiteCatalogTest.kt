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

import anystream.models.DownloadProtocol
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseProviderRow
import anystream.models.api.SiteCredential
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.engine.mock.respond
import torrentsearch.BuiltInProviders
import torrentsearch.models.Category
import torrentsearch.models.SearchParam
import torrentsearch.models.TorrentQuery

private fun account(vararg fields: SiteCredential) = ReleaseProviderConfig("https://13city.org", fields.associateWith { "name=value" })

class SiteCatalogTest :
    FunSpec({
        val sites = FakeWeb { error("No site is asked") }.sites

        fun findIds(
            address: String,
            protocol: DownloadProtocol? = null,
            hint: String? = null,
            config: ReleaseProviderConfig? = null,
        ) = sites.findByAddress(address, protocol, hint, config).map { it.routeId }

        test("a site with several ways to connect is there once") {
            val catalog = sites.findCatalog()
            catalog.sumOf { it.routes.size } shouldBe sites.descriptions.size
            catalog.map { it.id }.distinct() shouldHaveSize catalog.size
            catalog.none { it.id == "libre" } shouldBe true
            val city = catalog.single { it.id == "13city" }
            city.name shouldBe "13City"
            city.routes.map { it.id to it.name } shouldBe listOf("13city" to "API", "13city-html" to "Website")
            city.routes
                .first()
                .signIns
                .map { it.fields } shouldBe listOf(listOf("API_KEY", "PASSKEY"))
            city.aliases shouldContain "13city-api"
        }

        test("a site says what it has, also when its requests can't") {
            val expected = mapOf(
                "dmhy" to setOf(ReleaseCategory.ANIME),
                "gay-torrents" to setOf(ReleaseCategory.ADULT),
                "crackingpatching" to setOf(ReleaseCategory.SOFTWARE),
                "bitgamer" to setOf(ReleaseCategory.GAMES),
                "flood" to setOf(ReleaseCategory.MOVIES, ReleaseCategory.SHOWS),
                // Comics are books, and sound is music.
                "ebookbay" to setOf(ReleaseCategory.BOOKS, ReleaseCategory.AUDIOBOOKS),
                "proaudiotorrents" to setOf(ReleaseCategory.MUSIC, ReleaseCategory.SOFTWARE),
                "comicat" to setOf(ReleaseCategory.ANIME, ReleaseCategory.BOOKS, ReleaseCategory.MUSIC, ReleaseCategory.ADULT),
                // Its videos are only shows.
                "eztv" to setOf(ReleaseCategory.SHOWS),
                "mvgroupforum" to setOf(ReleaseCategory.SHOWS),
                "mvgroupmain" to setOf(ReleaseCategory.SHOWS),
                // They have everything.
                "btdirectory" to emptySet(),
                "damagnet" to emptySet(),
                "filemood" to emptySet(),
                "magnetdownload" to emptySet(),
                "torrentby" to emptySet(),
                "torrentkitty" to emptySet(),
                "torrentproject2" to emptySet(),
                "limetorrents" to emptySet(),
                // They can only be asked for everything.
                "thegeeks" to setOf(ReleaseCategory.SHOWS, ReleaseCategory.BOOKS, ReleaseCategory.AUDIOBOOKS),
                "theshow" to setOf(ReleaseCategory.SHOWS, ReleaseCategory.MUSIC, ReleaseCategory.BOOKS, ReleaseCategory.SOFTWARE),
                "rutor" to emptySet(),
            )
            expected.forEach { (id, categories) ->
                withClue(id) { sites.find(id).shouldNotBeNull().categories shouldBe categories }
            }
            sites
                .findCatalog()
                .flatMap { it.routes }
                .single { it.id == "gay-torrents" }
                .categories shouldBe listOf("ADULT")
            for (site in sites.descriptions) {
                withClue(site.routeId) {
                    site.abilities.categories.isEmpty() shouldBe false
                    // It's asked for all that it has, and those that nobody knows for everything.
                    site.abilities.categories shouldBe site.categories.ifEmpty { ReleaseCategory.entries.toSet() }
                    site.categories shouldContainAll site.abilities.latestCategories.filter { site.categories.isNotEmpty() }
                }
            }
        }

        test("a site whose requests don't know what it has is asked for everything") {
            val books = setOf(ReleaseCategory.MUSIC, ReleaseCategory.BOOKS)
            val expected = mapOf(
                "thegeeks" to setOf(ReleaseCategory.SHOWS, ReleaseCategory.BOOKS, ReleaseCategory.AUDIOBOOKS),
                "theoccult" to books + setOf(ReleaseCategory.MOVIES, ReleaseCategory.SHOWS),
                "theplace" to books + setOf(ReleaseCategory.MOVIES, ReleaseCategory.SHOWS),
                // Its videos are only shows.
                "theshow" to books + setOf(ReleaseCategory.SHOWS, ReleaseCategory.SOFTWARE),
                "thevault" to books + setOf(ReleaseCategory.MOVIES, ReleaseCategory.SHOWS, ReleaseCategory.SOFTWARE),
            )
            expected.forEach { (id, categories) ->
                withClue(id) {
                    sites.find(id).shouldNotBeNull().abilities.run {
                        this.categories shouldBe categories
                        unfilteredCategories shouldBe categories
                        latestCategories shouldBe categories
                        hasOneLatestList shouldBe true
                    }
                }
            }
        }

        test("every site can be asked for all that it has") {
            for (site in sites.descriptions) {
                val definition = BuiltInProviders.find(site.routeId).shouldNotBeNull()
                val capabilities = definition.capabilities
                val present = site.categories.ifEmpty { ReleaseCategory.entries.toSet() }
                for (category in present) {
                    withClue("${site.routeId} $category") {
                        val asked = definition.findCategory(category).shouldNotBeNull()
                        val byText = SearchParam.QUERY in capabilities.searchParams
                        val query = TorrentQuery {
                            this.category = asked
                            if (byText) content = "Example" else imdbId = "tt0111161"
                        }
                        definition.canSearch(query) shouldBe true
                    }
                }
                // Those without any list of new releases are the only exception.
                if (capabilities.latestCategories.isNotEmpty()) {
                    withClue(site.routeId) { site.abilities.latestCategories shouldBe present }
                }
                // The list of everything is never read for each category.
                val unfiltered = site.abilities.latestCategories.filter { definition.findLatestCategory(it) == Category.ALL }
                withClue(site.routeId) { (unfiltered.size < 2 || site.abilities.hasOneLatestList) shouldBe true }
            }
        }

        test("what can't work says why") {
            val problems = sites.descriptions.filter { it.problem != null }
            problems.map { it.routeId } shouldContainAll listOf("postman")
            problems.forEach { site -> withClue(site.routeId) { site.toRoute().problem.shouldNotBeNull() } }
        }

        test("an address finds its site") {
            findIds("https://nyaa.si/") shouldBe listOf("nyaa")
            findIds("https://www.nyaa.si") shouldBe listOf("nyaa")
            findIds("nyaa.si/?page=rss") shouldBe listOf("nyaa")
            // With or without www, whichever of them the library knows.
            findIds("https://torrentmac.net") shouldBe listOf("mactorrentsdownload")
            findIds("https://www.torrentmac.net") shouldBe listOf("mactorrentsdownload")
            findIds("https://www.13city.org") shouldContainExactlyInAnyOrder listOf("13city", "13city-html")
            findIds("https://www.13city.org", hint = "13city-html") shouldBe listOf("13city-html")
            findIds("https://other.nyaa.si").shouldBeEmpty()
            findIds("https://unknown.test").shouldBeEmpty()
            findIds("not an address").shouldBeEmpty()
        }

        test("several sites with one address are left to a person, unless something tells them apart") {
            val both = listOf("13city", "13city-html")
            findIds("https://13city.org") shouldContainExactlyInAnyOrder both
            findIds("https://13city.org", hint = "13city-html") shouldBe listOf("13city-html")
            findIds("https://13city.org", hint = "13city-api") shouldBe listOf("13city")
            findIds("https://13city.org", hint = "nyaa") shouldContainExactlyInAnyOrder both
            findIds("https://13city.org", config = account(SiteCredential.COOKIES)) shouldBe listOf("13city-html")
            findIds("https://13city.org", config = account(SiteCredential.API_KEY, SiteCredential.PASSKEY)) shouldBe listOf("13city")

            val address = "https://feed.animetosho.net"
            findIds(address).size shouldBe 2
            for (protocol in DownloadProtocol.entries) {
                sites.findByAddress(address, protocol).map { it.protocol } shouldBe listOf(protocol)
            }
        }

        test("some need less for a search than for a download") {
            val onlyKey = account(SiteCredential.API_KEY)
            sites.canSignIn("13city", onlyKey, onlySearches = true) shouldBe true
            sites.canSignIn("13city", onlyKey, onlySearches = false) shouldBe false
            sites.canSignIn("13city", account(), onlySearches = true) shouldBe false
            sites.canSignIn("unknown", onlyKey, onlySearches = true) shouldBe false
        }

        test("accounts without a name are counted") {
            fun account(
                id: String,
                routeId: String?,
                name: String? = null,
            ) = ReleaseProviderRow(
                id = ReleaseProviderId(id),
                routeId = routeId,
                name = name,
                isEnabled = true,
                priority = 25,
                minimumSeeders = 1,
                needsBothGoals = false,
                packNeedsBothGoals = false,
                multiLanguages = "[]",
            )
            val rows = listOf(
                account("2", "nzbgeek"),
                account("nzbgeek", "nzbgeek"),
                account("3", "nzbgeek", name = "Of a friend"),
                account("gone", "gone"),
                account("nyaa", null),
            )
            sites.findNames(rows).mapKeys { it.key.value } shouldBe mapOf(
                "nzbgeek" to "NZBgeek",
                "2" to "NZBgeek 2",
                "3" to "Of a friend",
                "gone" to "gone",
                "nyaa" to "Nyaa",
            )
            sites.findSite(rows[3]).shouldBeNull()
        }

        test("cookies are what a browser sends") {
            splitCookies("a=b; c=d=e;; ") shouldBe listOf("a=b", "c=d=e")
            ReleaseProviderConfig(
                "https://site.test",
                mapOf(SiteCredential.COOKIES to "session=abcdef; x=1", SiteCredential.USERNAME to "someone", SiteCredential.PIN to "1234"),
            ).findSecrets() shouldContainExactlyInAnyOrder listOf("abcdef", "session=abcdef; x=1")
        }

        test("long keys in JSON are read, endless ones aren't") {
            val web = FakeWeb { respond("") }
            web.sites.close()
            val key = "a".repeat(2_000)
            val answer = """{"a":"$key"}"""
            shortenRuns(answer.encodeToByteArray()).decodeToString() shouldBe answer
            shortenRuns("""{"a":"${"9".repeat(50_000)}"}""".encodeToByteArray()).size shouldBe 4_000 + 8
        }
    })
