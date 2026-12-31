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
import anystream.acquisition.provider.ReleaseCategory
import anystream.acquisition.provider.ReleaseMatch
import anystream.acquisition.provider.ReleaseProviderException
import anystream.acquisition.provider.ReleaseProviderProblem
import anystream.acquisition.provider.ReleaseQuery
import anystream.acquisition.provider.StoredReleaseProviders
import anystream.db.ReleaseProviderDao
import anystream.db.bindTestDatabase
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseProviderRow
import anystream.models.api.SiteCredential
import anystream.util.PublicHttp
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Clock

private const val TITLE = "Example.Movie.2020.1080p.WEB.H264-GRP"
private val SITE = ReleaseProviderId("nzbgeek")
private val NZB = """<?xml version="1.0"?><nzb xmlns="http://www.newzbin.com/DTD/2003/nzb"></nzb>""".encodeToByteArray()
private const val RELEASES = """<?xml version="1.0" encoding="UTF-8"?>
    <rss version="2.0" xmlns:newznab="http://www.newznab.com/DTD/2010/feeds/attributes/"><channel>
    <newznab:response offset="0" total="1"/><item><title>$TITLE</title>
    <guid isPermaLink="false">https://nzb.test/details/abc</guid>
    <pubDate>Wed, 01 Jul 2026 20:15:30 +0000</pubDate><size>1500000000</size>
    <enclosure url="https://nzb.test/api?t=get&amp;id=abc&amp;apikey=a-hidden-key" length="1500000000" type="application/x-nzb"/>
    <newznab:attr name="category" value="2040"/><newznab:attr name="guid" value="abc"/></item></channel></rss>"""

private object LimitSecrets : SecretStore {
    override fun encrypt(text: String): String = text.reversed()

    override fun decrypt(text: String): String = text.reversed()
}

/** The accounts together with what really loads the files. */
class SiteLimitsTest :
    FunSpec({
        val db by bindTestDatabase()

        for (isStored in listOf(false, true)) {
            test("the only download of a day loads one file of a ${if (isStored) "stored" else "fresh"} release") {
                val searches = AtomicInteger()
                val files = AtomicInteger()
                val engine = MockEngine {
                    searches.incrementAndGet()
                    respond(RELEASES)
                }
                val http = PublicHttp {
                    HttpClient(
                        MockEngine {
                            files.incrementAndGet()
                            respond(NZB)
                        },
                    )
                }
                val sites =
                    BuiltInReleaseProviders(engine, PublicReleaseFiles(DownloadSourceReader(http)), { false }, ClockCheck(Clock.System))
                val dao = ReleaseProviderDao(db)
                val providers = StoredReleaseProviders(dao, sites, LimitSecrets, {}, Clock.System)
                val row = ReleaseProviderRow(
                    id = SITE,
                    routeId = SITE.value,
                    isEnabled = true,
                    priority = 25,
                    minimumSeeders = 1,
                    needsBothGoals = false,
                    packNeedsBothGoals = false,
                    multiLanguages = "[]",
                    downloadLimit = 1,
                )
                dao.save(providers.withCredentials(row, mapOf(SiteCredential.API_KEY to "a-hidden-key")))
                providers.use {
                    val site = providers.find(SITE).shouldNotBeNull().provider
                    val query = ReleaseQuery(ReleaseCategory.MOVIES).apply { text = "Example Movie" }
                    val found = site.search(query).releases.single()
                    val release = if (!isStored) {
                        found
                    } else {
                        ReleaseMatch(found.id, found.title).apply { reference = found.reference }
                    }
                    site.open(release).nzbFile shouldBe NZB
                    files.get() shouldBe 1
                    val expected = if (isStored) 2 else 1
                    searches.get() shouldBe expected

                    shouldThrow<ReleaseProviderException> { site.open(release) }.problem shouldBe ReleaseProviderProblem.LIMIT_REACHED
                    files.get() shouldBe 1
                    searches.get() shouldBe expected
                    providers.findStatus(SITE).run {
                        searchCount shouldBe expected
                        downloadCount shouldBe 1
                    }
                }
            }
        }
    })
