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
import anystream.models.SearchCategory
import anystream.models.api.CatalogSite
import anystream.models.api.SiteAccess
import anystream.models.api.SiteCredential
import anystream.models.api.SiteRoute
import anystream.models.api.SiteSignIn
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTime

class SiteIndexTest :
    FunSpec({
        val index = SiteIndex(FakeSites.catalog.sites)
        val all = SiteFilter(content = SiteContent.ALL)

        fun SiteIndex.ids(
            text: String = "",
            filter: SiteFilter = SiteFilter(),
        ) = find(text, filter).sites.map { it.id }

        test("the name counts most, then other names and addresses") {
            index.ids("n").first() shouldBe "nordzb"
            index.ids("harbor") shouldContainExactly listOf("twin")
            index.ids("north-index") shouldContainExactly listOf("nordzb")
            index.ids("bay-two.test") shouldContainExactly listOf("bay")
            index.ids("HIGH wall") shouldContainExactly listOf("wall")
            index.ids("?").shouldBeEmpty()
            index.ids(" ").size shouldBe index.ids().size
        }

        test("one connection has to match all filters") {
            index.ids(filter = SiteFilter(protocol = DownloadProtocol.USENET)) shouldContainExactly listOf("nordzb")
            index.ids(filter = SiteFilter(isWithoutAccount = true)) shouldContainExactly listOf("bay", "wall")
            index.ids(filter = SiteFilter(language = "fr")) shouldContainExactly listOf("twin")
            index.ids(filter = SiteFilter(content = SiteContent.ANIME)) shouldContainExactly listOf("tongari")
            index.ids(filter = SiteFilter(language = "ja")).shouldBeEmpty()
            val mixed = CatalogSite(
                id = "mixed",
                name = "Mixed",
                routes = listOf(
                    FakeSites.route("a", protocol = DownloadProtocol.USENET, signIns = listOf(FakeSites.signIn(SiteCredential.API_KEY))),
                    FakeSites.route("b"),
                ),
            )
            val both = SiteIndex(listOf(mixed))
            both.ids(filter = SiteFilter(DownloadProtocol.USENET, isWithoutAccount = true)).shouldBeEmpty()
            // The form starts with the one that was looked for.
            both.findRoute(mixed, SiteFilter(isWithoutAccount = true))?.id shouldBe "b"
            both.findRoute(mixed, SiteFilter())?.id shouldBe "a"
        }

        test("only adult sites have their own filter, and what nobody knows is in all of them") {
            val adult = listOf(SearchCategory.ADULT, SearchCategory.OTHER)
            val sites = SiteIndex(
                listOf(
                    CatalogSite("only", "Only", listOf(FakeSites.route("only", categories = adult))),
                    CatalogSite("also", "Also", listOf(FakeSites.route("also", categories = adult + SearchCategory.MOVIES))),
                    CatalogSite("unknown", "Unknown", listOf(FakeSites.route("unknown", categories = emptyList()))),
                ),
            )
            sites.ids() shouldContainExactly listOf("also", "unknown")
            sites.ids(filter = all) shouldContainExactly listOf("also", "unknown")
            sites.ids(filter = SiteFilter(content = SiteContent.ADULT)) shouldContainExactly listOf("only", "also", "unknown")
            sites.contents shouldContainExactly listOf(SiteContent.WATCH, SiteContent.ADULT, SiteContent.ALL)
        }

        test("a way to sign in that only newer apps know isn't offered") {
            val route = FakeSites.route("a", signIns = listOf(SiteSignIn(listOf("FINGERPRINT")), FakeSites.signIn(SiteCredential.COOKIES)))
            route.knownSignIns shouldContainExactly listOf(listOf(SiteCredential.COOKIES))
            route.obstacle.shouldBeNull()
            FakeSites.route("b", signIns = listOf(SiteSignIn(listOf("FINGERPRINT")))).obstacle shouldBe NEWER_APP
            SiteRoute("c", "C", DownloadProtocol.TORRENT, access = SiteAccess.PUBLIC.name).accountText shouldBe "No account needed"
        }

        test("each letter is quick with as many sites as there are") {
            val many = SiteIndex(FakeSites.many().sites)
            many.find("site", all).count shouldBe 640
            // For a phone it's still far less than a frame.
            val time = measureTime { repeat(100) { many.find("site 0${it % 10}", all) } } / 100
            time shouldBeLessThan 5.milliseconds
        }

        test("sites that surely have what is looked for come before those that nobody knows") {
            val anything = SearchCategory.entries - SearchCategory.ADULT
            val sites = SiteIndex(
                listOf(
                    CatalogSite("any", "Any", listOf(FakeSites.route("any", categories = anything))),
                    CatalogSite("both", "Both", listOf(FakeSites.route("one", categories = anything), FakeSites.route("two"))),
                    CatalogSite("empty", "Empty", listOf(FakeSites.route("empty", categories = emptyList()))),
                    CatalogSite("music", "Music", listOf(FakeSites.route("music", categories = listOf(SearchCategory.MUSIC)))),
                    CatalogSite("wall", "Wall", listOf(FakeSites.route("wall", problem = "Closed"))),
                    CatalogSite("watch", "Watch", listOf(FakeSites.route("watch"))),
                ),
            )
            sites.ids() shouldContainExactly listOf("both", "watch", "any", "empty", "wall")
            sites.ids(filter = SiteFilter(content = SiteContent.MUSIC)) shouldContainExactly listOf("music", "any", "both", "empty")
            sites.ids(filter = SiteFilter(content = SiteContent.ADULT)) shouldContainExactly listOf("any", "both", "empty")
            // Everything is in all of them.
            sites.ids(filter = all) shouldContainExactly listOf("any", "both", "empty", "music", "watch", "wall")
            sites.contents shouldContainExactly listOf(SiteContent.WATCH, SiteContent.MUSIC, SiteContent.ALL)
            sites.findRoute(sites.find("both")!!, SiteFilter())?.id shouldBe "two"
        }
    })
