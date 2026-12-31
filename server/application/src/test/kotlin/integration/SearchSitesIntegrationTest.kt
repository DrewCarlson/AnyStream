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
package anystream.integration

import anystream.db.SettingsDao
import anystream.json
import anystream.models.DownloadClientType
import anystream.models.ProviderProblem
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseSearchId
import anystream.models.SearchCategory
import anystream.models.api.AcquisitionError
import anystream.models.api.DownloadClientBody
import anystream.models.api.DownloadClientSettings
import anystream.models.api.DownloadReleaseBody
import anystream.models.api.NewReleaseProviderBody
import anystream.models.api.ReleaseFileChoice
import anystream.models.api.ReleaseProviderBody
import anystream.models.api.ReleaseProviderCheck
import anystream.models.api.ReleaseProviderInfo
import anystream.models.api.ReleaseProviderSettings
import anystream.models.api.ReleaseProvidersResponse
import anystream.models.api.ReleaseSearchInfo
import anystream.models.api.SearchReleasesBody
import anystream.models.api.SearchableProvidersResponse
import anystream.models.api.SiteCatalog
import anystream.service.acquisition.FakeDownloadClients
import anystream.settings.ServerSettings
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.call.body
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.etag
import java.util.concurrent.CopyOnWriteArrayList

private const val SITES = "release-providers"
private const val COOKIE = "hidden-cookie-1"
private const val OTHER_COOKIE = "hidden-cookie-2"
private const val PASSWORD = "hidden-password"
private val HIDDEN = listOf(COOKIE, OTHER_COOKIE, PASSWORD)
private const val SITE_LIST = """<div class="searchitem"><h3><a href="/story/7">Film</a></h3></div>"""
private const val TWO_FILES = """<div id="tabs"><div class="torrent_c">
    <div id="torrent_7_info"></div><div id="torrent_8_info"></div></div></div>"""
private const val THANKS_LIST = """<table class="tableinborder"><tr class="torrent"><td></td>
    <td><a class=torrentlink href="details.php?id=7" title="Example">Example</a><a href="/browse.php?category=1"></a></td><td></td><td></td>
    <td>2 GiB</td><td>2 GiB</td><td>18</td><td>18</td><td>2</td><td>10</td></tr></table>"""
private val TORRENT = (
    "d8:announce40:https://tracker.test/0123456789/announce" +
        "4:infod6:lengthi5e4:name8:Film.mkv12:piece lengthi16384e6:pieces20:aaaaaaaaaaaaaaaaaaaa7:privatei1eee"
).encodeToByteArray()

private suspend fun IntegrationTestScope.call(
    session: String,
    method: HttpMethod,
    path: String,
    body: String? = null,
    tag: String? = null,
): HttpResponse {
    val response = client.request("/api/$path") {
        this.method = method
        withSession(session)
        tag?.let { header(HttpHeaders.IfNoneMatch, it) }
        if (body != null) {
            contentType(ContentType.Application.Json)
            setBody(body)
        }
    }
    val text = response.bodyAsText()
    withClue("${method.value} $path") { HIDDEN.forEach { text shouldNotContain it } }
    return response
}

private fun new(
    cookie: String?,
    settings: ReleaseProviderSettings = ReleaseProviderSettings(isEnabled = true),
): String = json.encodeToString(NewReleaseProviderBody("anidub", settings, cookie?.let { mapOf("COOKIES" to "sid=$it") }.orEmpty()))

private suspend fun IntegrationTestScope.addClient(session: String) {
    val settings =
        DownloadClientSettings(DownloadClientType.QBITTORRENT, name = "Client", url = "http://client.test:8080", username = "admin")
    val body = json.encodeToString(DownloadClientBody(settings, secret = "right password"))
    call(session, HttpMethod.Post, "download-clients", body).status shouldBe HttpStatusCode.OK
}

/** The only release that is found. */
private suspend fun IntegrationTestScope.findRelease(
    session: String,
    text: String,
    category: SearchCategory,
): Pair<ReleaseSearchId, String> {
    val body = json.encodeToString(SearchReleasesBody(text = text, category = category))
    val id = call(session, HttpMethod.Post, "releases/searches", body).body<ReleaseSearchInfo>().id
    val search = awaitValue("the end of the search") {
        call(session, HttpMethod.Get, "releases/searches/$id").body<ReleaseSearchInfo>().takeUnless { it.isRunning }
    }
    return id to search.releases.single().id
}

private suspend fun IntegrationTestScope.download(
    session: String,
    release: Pair<ReleaseSearchId, String>,
    fileId: String? = null,
): HttpResponse {
    val (searchId, id) = release
    val body = json.encodeToString(DownloadReleaseBody(id, ignoresRefusals = true, fileId = fileId))
    return call(session, HttpMethod.Post, "releases/searches/$searchId/download", body)
}

private suspend fun IntegrationTestScope.findSites(session: String): List<ReleaseProviderInfo> =
    call(session, HttpMethod.Get, SITES).body<ReleaseProvidersResponse>().providers

class SearchSitesIntegrationTest :
    FunSpec({
        test("sites are found, added twice, changed and removed, without showing what signs in") {
            val asked = CopyOnWriteArrayList<String>()
            val handler: ExternalHttpHandler = { request ->
                if ("anidub" in request.url.host) {
                    asked += request.headers[HttpHeaders.Cookie].orEmpty()
                    respond(SITE_LIST)
                } else {
                    null
                }
            }
            val logs = recordLogs {
                integrationTest(httpHandler = handler) {
                    val admin = signupAdmin()
                    val catalog = call(admin, HttpMethod.Get, "$SITES/catalog")
                    val tag = catalog.etag().shouldNotBeNull()
                    call(admin, HttpMethod.Get, "$SITES/catalog", tag = tag).status shouldBe HttpStatusCode.NotModified
                    catalog.body<SiteCatalog>().language shouldBe "en"
                    SettingsDao(db).save(mapOf(ServerSettings.Language.key to "\"sv\""))
                    call(admin, HttpMethod.Get, "$SITES/catalog", tag = tag).body<SiteCatalog>().language shouldBe "sv"
                    val site = catalog.body<SiteCatalog>().sites.single { site -> site.routes.any { it.id == "anidub" } }
                    site.routes
                        .single { it.id == "anidub" }
                        .signIns
                        .any { it.fields == listOf("COOKIES") }
                        .shouldBeTrue()

                    // Nothing is saved by a test, and nothing is asked without an account.
                    call(admin, HttpMethod.Post, "$SITES/check", new(COOKIE)).body<ReleaseProviderCheck>().isWorking.shouldBeTrue()
                    asked.single() shouldContain COOKIE
                    call(admin, HttpMethod.Post, "$SITES/check", new(null)).status shouldBe HttpStatusCode.UnprocessableEntity
                    call(admin, HttpMethod.Post, SITES, new(null)).status shouldBe HttpStatusCode.UnprocessableEntity
                    call(admin, HttpMethod.Post, SITES, """{"routeId":"unknown","settings":{}}""").run {
                        status shouldBe HttpStatusCode.UnprocessableEntity
                        bodyAsText() shouldContain "doesn't know"
                    }
                    call(admin, HttpMethod.Post, SITES, """{"routeId":"anidub","credentials":{"COOKIES":"$COOKIE"}""").status shouldBe
                        HttpStatusCode.UnprocessableEntity
                    findSites(admin).shouldBeEmpty()

                    val first = call(admin, HttpMethod.Post, SITES, new(COOKIE))
                    first.status shouldBe HttpStatusCode.Created
                    val settings = ReleaseProviderSettings(isEnabled = true, name = "Another", priority = 25)
                    val second = call(admin, HttpMethod.Post, SITES, new(OTHER_COOKIE, settings)).body<ReleaseProviderInfo>()
                    first.body<ReleaseProviderInfo>().run {
                        id shouldBe ReleaseProviderId("anidub")
                        savedFields shouldBe listOf("COOKIES")
                        needsKey.shouldBeFalse()
                        siteId shouldBe site.id
                        siteName shouldBe site.name
                    }
                    second.name shouldBe "Another"
                    second.siteName shouldBe site.name
                    // With the same priority, the name decides.
                    call(admin, HttpMethod.Get, "releases/providers").body<SearchableProvidersResponse>().providers.map { it.id } shouldBe
                        findSites(admin).map { it.id }

                    val preferred = ReleaseProviderBody(ReleaseProviderSettings(isEnabled = true, name = "Another", priority = 1))
                    call(admin, HttpMethod.Put, "$SITES/${second.id}", json.encodeToString(preferred)).status shouldBe HttpStatusCode.OK
                    call(admin, HttpMethod.Get, "releases/providers").body<SearchableProvidersResponse>().providers.map { it.id } shouldBe
                        listOf(second.id, ReleaseProviderId("anidub"))

                    val login = mapOf("USERNAME" to "person", "PASSWORD" to PASSWORD)
                    val member = json.encodeToString(NewReleaseProviderBody("letseed", ReleaseProviderSettings(), login))
                    call(admin, HttpMethod.Post, SITES, member).body<ReleaseProviderInfo>().savedFields.toSet() shouldBe login.keys
                    call(admin, HttpMethod.Post, SITES, member.dropLast(1)).status shouldBe HttpStatusCode.UnprocessableEntity
                    call(admin, HttpMethod.Delete, "$SITES/letseed").status shouldBe HttpStatusCode.NoContent

                    val off = ReleaseProviderBody(ReleaseProviderSettings(name = "Another"))
                    call(admin, HttpMethod.Put, "$SITES/${second.id}", json.encodeToString(off)).body<ReleaseProviderInfo>().run {
                        this.settings.isEnabled.shouldBeFalse()
                        savedFields shouldBe listOf("COOKIES")
                    }
                    findSites(admin).size shouldBe 2
                    val moved = ReleaseProviderBody(ReleaseProviderSettings(isEnabled = true, address = "https://other.test"))
                    listOf(HttpMethod.Put to "", HttpMethod.Post to "/check").forEach { (method, end) ->
                        call(admin, method, "$SITES/anidub$end", json.encodeToString(moved)).run {
                            status shouldBe HttpStatusCode.UnprocessableEntity
                            bodyAsText() shouldContain "again"
                        }
                    }
                    call(admin, HttpMethod.Get, "admin/health").status shouldBe HttpStatusCode.OK

                    call(admin, HttpMethod.Delete, "$SITES/anidub").status shouldBe HttpStatusCode.NoContent
                    call(admin, HttpMethod.Delete, "$SITES/anidub").status shouldBe HttpStatusCode.NotFound
                    // An app that still has it in its list doesn't bring it back.
                    call(admin, HttpMethod.Put, "$SITES/anidub", json.encodeToString(off)).status shouldBe HttpStatusCode.NotFound
                    findSites(admin).single().id shouldBe second.id
                    asked.size shouldBe 1
                }
            }
            HIDDEN.forEach { logs.find(it).shouldBeEmpty() }
        }

        test("a person chooses one of several files of a release") {
            val programs = FakeDownloadClients()
            val files = CopyOnWriteArrayList<String>()
            val handler: ExternalHttpHandler = { request ->
                when {
                    "anidub" !in request.url.host -> {
                        null
                    }

                    "download" in request.url.encodedPath -> {
                        files += request.url.parameters["id"].orEmpty()
                        respond(TORRENT)
                    }

                    request.url.encodedPath == "/story/7" -> {
                        respond(TWO_FILES)
                    }

                    else -> {
                        respond(SITE_LIST)
                    }
                }
            }
            val logs = recordLogs {
                integrationTest(downloadClients = programs, httpHandler = handler) {
                    val admin = signupAdmin()
                    addClient(admin)
                    call(admin, HttpMethod.Post, SITES, new(COOKIE)).status shouldBe HttpStatusCode.Created
                    val release = findRelease(admin, "Film", SearchCategory.ANIME)
                    val choice = download(admin, release)
                    choice.status shouldBe HttpStatusCode.Conflict
                    val options = choice.body<ReleaseFileChoice>().files
                    options.map { it.id } shouldBe listOf("anidub:7", "anidub:8")
                    files.shouldBeEmpty()
                    download(admin, release, "anidub:8").status shouldBe HttpStatusCode.OK
                    files.single() shouldBe "8"
                    awaitValue("the download in the client") { programs.qBittorrent.requests.singleOrNull() }
                        .source.torrentFile
                        .shouldNotBeNull()
                    findSites(admin)
                        .single()
                        .status.problem
                        .shouldBeNull()
                }
            }
            logs.find(COOKIE).shouldBeEmpty()
        }

        test("a site that wants thanks only gives files to whoever allows them") {
            val thanks = CopyOnWriteArrayList<String>()
            val programs = FakeDownloadClients()
            val handler: ExternalHttpHandler = { request ->
                val path = request.url.encodedPath
                when {
                    request.url.host != "letseed.org" -> {
                        null
                    }

                    path == "/browse.php" -> {
                        respond(THANKS_LIST)
                    }

                    path == "/download.php" -> {
                        respond(TORRENT)
                    }

                    path == "/details.php" -> {
                        respond("""<a href="download.php?id=7">File</a>""")
                    }

                    else -> {
                        thanks += "${request.method.value} $path"
                        respond("ok")
                    }
                }
            }
            integrationTest(downloadClients = programs, httpHandler = handler) {
                val admin = signupAdmin()
                addClient(admin)
                val body = NewReleaseProviderBody("letseed", ReleaseProviderSettings(isEnabled = true), mapOf("COOKIES" to "sid=$COOKIE"))
                call(admin, HttpMethod.Post, SITES, json.encodeToString(body)).body<ReleaseProviderInfo>().run {
                    route?.needsThanks shouldBe true
                    settings.allowsThanks.shouldBeFalse()
                }
                val release = findRelease(admin, "Example", SearchCategory.MOVIES)
                download(admin, release).body<AcquisitionError>().providerProblem shouldBe ProviderProblem.THANKS_NEEDED
                thanks.shouldBeEmpty()
                findSites(admin)
                    .single()
                    .status.problem
                    .shouldBeNull()

                val allowed = ReleaseProviderBody(ReleaseProviderSettings(isEnabled = true, allowsThanks = true))
                call(admin, HttpMethod.Put, "$SITES/letseed", json.encodeToString(allowed)).status shouldBe HttpStatusCode.OK
                download(admin, release).status shouldBe HttpStatusCode.OK
                thanks.single() shouldContain "POST"
            }
        }
    })
