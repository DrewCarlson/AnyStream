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
package anystream.acquisition

import anystream.acquisition.download.DownloadClientConfig
import anystream.acquisition.download.DownloadRequest
import anystream.acquisition.provider.DownloadSource
import anystream.acquisition.provider.ReleaseFileRequest
import anystream.acquisition.provider.ReleaseMatch
import anystream.acquisition.provider.ReleaseProviderConfig
import anystream.models.DownloadClientType
import anystream.models.api.AddClientDownloadBody
import anystream.models.api.DownloadClientBody
import anystream.models.api.DownloadClientSettings
import anystream.models.api.ReleaseProviderBody
import anystream.models.api.ReleaseProviderSettings
import anystream.models.api.SiteCredential
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.string.shouldNotContain

class SecretsStayHiddenTest :
    FunSpec({
        test("texts for the log don't have links, passwords or keys") {
            val source = DownloadSource.ofMagnetLink("magnet:?hidden")
            val settings = DownloadClientSettings(DownloadClientType.SABNZBD, "SABnzbd", url = "http://localhost:8080")
            listOf(
                source,
                DownloadRequest(source, "tag", "name").apply { password = "hidden" },
                ReleaseMatch("id", "title").apply {
                    link = "hidden"
                    reference = "hidden"
                },
                ReleaseFileRequest("https://site.test/hidden", mapOf("Cookie" to "hidden")),
                DownloadClientConfig("id", "name", "http://localhost", null, "hidden", "anystream", null),
                DownloadClientBody(settings, secret = "hidden"),
                ReleaseProviderConfig("https://site.test", mapOf(SiteCredential.API_KEY to "hidden", SiteCredential.COOKIES to "a=hidden")),
                ReleaseProviderBody(ReleaseProviderSettings(), key = "hidden", credentials = mapOf("PASSWORD" to "hidden")),
                AddClientDownloadBody(link = "hidden", file = "hidden"),
            ).forEach { it.toString() shouldNotContain "hidden" }
        }
    })
