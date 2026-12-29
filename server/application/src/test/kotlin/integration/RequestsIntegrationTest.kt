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

import anystream.acquisition.download.ClientDownloadState
import anystream.acquisition.download.ClientFile
import anystream.json
import anystream.library.files.MeasuredFile
import anystream.metadata.testing.WireFixtures
import anystream.models.AcquisitionStart
import anystream.models.AcquisitionState
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.DownloadClientType
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.RequestIssue
import anystream.models.RequestMode
import anystream.models.RequestNews
import anystream.models.RequestProblem
import anystream.models.RequestProgress
import anystream.models.RequestScope
import anystream.models.RequestState
import anystream.models.StreamEncoding
import anystream.models.StreamEncodingId
import anystream.models.StreamEncodingType
import anystream.models.api.AcquisitionInfo
import anystream.models.api.AcquisitionsResponse
import anystream.models.api.ApproveRequestsBody
import anystream.models.api.CreateRequestBody
import anystream.models.api.DenyRequestsBody
import anystream.models.api.DownloadClientBody
import anystream.models.api.DownloadClientSettings
import anystream.models.api.DownloadReleaseBody
import anystream.models.api.FileNamePatterns
import anystream.models.api.LibraryImportSettings
import anystream.models.api.MediaRequest
import anystream.models.api.MovieResponse
import anystream.models.api.ReleaseSearchInfo
import anystream.models.api.RequestError
import anystream.models.api.RequestReview
import anystream.models.api.RequestTarget
import anystream.models.api.RequestTargetBody
import anystream.models.api.RequestToReview
import anystream.models.api.RequestsCount
import anystream.models.api.RequestsResponse
import anystream.models.api.RequestsResult
import anystream.models.api.RequestsToReviewResponse
import anystream.models.api.SearchReleasesBody
import anystream.models.api.SeenRequestsBody
import anystream.models.api.SettingChange
import anystream.models.api.SettingChanges
import anystream.models.api.StorageFilesBody
import anystream.models.api.StorageFilesResponse
import anystream.models.api.StorageRemovalBody
import anystream.models.api.StorageRemovalResponse
import anystream.service.acquisition.FakeDownloadClients
import anystream.service.acquisition.FakeDownloadProgram
import anystream.settings.ServerSettings
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.headersOf
import kotlinx.coroutines.delay
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.nio.file.FileSystem
import kotlin.io.path.createDirectories
import kotlin.io.path.extension
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.name
import kotlin.io.path.walk
import kotlin.io.path.writeBytes
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val LIBRARIES = """
/media
├── [Movies]
└── [TV]
"""
private const val MEMENTO = "wire:movie:77"
private const val THE_PITT = "wire:tv:250307"
private const val BEST = "Memento.2000.1080p.BluRay.x264-BEST"
private const val SECOND = "Memento.2000.1080p.WEB-DL.x264-SECOND"
private const val EPISODES = 2
private const val FILE_SIZE = 16 * 1024 * 1024
private val RUNTIME = 10.minutes

private fun readFixture(name: String): JsonObject =
    Json.parseToJsonElement(checkNotNull(WireFixtures::class.java.getResource("/wire/$name.json")).readText()).jsonObject

private operator fun JsonObject.plus(entry: Pair<String, JsonElement>) = JsonObject(this.toMap() + entry)

/** As short as the files of the tests. */
private val SHORT_MOVIE = readFixture("movie-memento") + ("runtime" to JsonPrimitive(RUNTIME.toIsoString()))

/** With two seasons of a few episodes, and a third one without any. */
private val SHORT_SHOW = readFixture("tv-pitt").let { show ->
    val seasons = show.getValue("seasons").jsonArray.map { season ->
        val episodes = season.jsonObject.getValue("episodes").jsonArray
        val some = episodes.take(EPISODES).map {
            it.jsonObject + ("runtime" to JsonPrimitive(RUNTIME.inWholeMinutes)) + ("airDate" to JsonPrimitive("2025-01-09T00:00:00Z"))
        }
        season.jsonObject + ("episodes" to JsonArray(some)) + ("episodeCount" to JsonPrimitive(EPISODES))
    }
    show + ("seasons" to JsonArray(seasons))
}

private val shortTitles: ExternalHttpHandler = { request ->
    when (request.url.encodedPath) {
        "/movie/77" -> SHORT_MOVIE
        "/tv/250307" -> SHORT_SHOW
        else -> null
    }?.let { respond("$it", headers = headersOf(HttpHeaders.ContentType, "application/json")) }
}

private fun measured(): MeasuredFile {
    val video = StreamEncoding(
        id = StreamEncodingId("video"),
        mediaLinkId = MediaLinkId("measured"),
        codecName = "h264",
        type = StreamEncodingType.VIDEO,
        width = 1920,
        height = 1080,
        duration = RUNTIME,
        default = true,
    )
    val sound = video.copy(id = StreamEncodingId("sound"), codecName = "ac3", type = StreamEncodingType.AUDIO, width = null, height = null)
    return MeasuredFile(RUNTIME, listOf(video, sound))
}

private fun pack(season: Int) = "The.Pitt.S0$season.1080p.WEB-DL.x264-PACK"

private fun packs(seasons: IntRange) = seasons.map { showTorrent(10 + it, pack(it), size = 1_000_000_000) }

/** A server with fakes for everything outside of it. */
private class RequestTest(
    private val storage: TestStorage? = null,
) {
    val sites = FakeSites()
    val programs = FakeDownloadClients()
    val program: FakeDownloadProgram = programs.qBittorrent.withSpace()

    fun run(block: suspend IntegrationTestScope.() -> Unit) =
        integrationTest(
            LIBRARIES,
            downloadClients = programs,
            httpHandler = sites.handler,
            wireHandler = shortTitles,
            measure = { measured() },
            storage = storage,
            timeout = 180.seconds,
            block = block,
        )
}

private suspend fun IntegrationTestScope.send(
    session: String,
    method: HttpMethod,
    path: String,
    body: String? = null,
): HttpResponse =
    client.request("/api/$path") {
        this.method = method
        withSession(session)
        if (body != null) {
            contentType(ContentType.Application.Json)
            setBody(body)
        }
    }

private suspend inline fun <reified T : Any> IntegrationTestScope.get(
    session: String,
    path: String,
): T = send(session, HttpMethod.Get, path).read(path)

private suspend inline fun <reified B : Any, reified T : Any> IntegrationTestScope.post(
    session: String,
    path: String,
    body: B,
    status: HttpStatusCode = HttpStatusCode.OK,
): T = send(session, HttpMethod.Post, path, json.encodeToString(body)).read(path, status)

private suspend inline fun <reified T : Any> HttpResponse.read(
    path: String,
    expected: HttpStatusCode = HttpStatusCode.OK,
): T {
    val text = bodyAsText()
    withClue("$path: $text") { status shouldBe expected }
    return json.decodeFromString(text)
}

/** Everything that downloads need. */
private suspend fun IntegrationTestScope.setUpDownloads(): String {
    val admin = signupAdmin()
    val settings = DownloadClientSettings(
        type = DownloadClientType.QBITTORRENT,
        name = "Secret client",
        url = "http://client.test:8080",
        username = "admin",
    )
    send(admin, HttpMethod.Post, "download-clients", json.encodeToString(DownloadClientBody(settings, secret = "right password")))
        .status shouldBe HttpStatusCode.OK
    saveSite(admin).status shouldBe HttpStatusCode.OK
    graph.settingsDao.save(NO_KEPT_SPACE)
    listLibraries(admin).filter { it.mediaKind == MediaKind.MOVIE || it.mediaKind == MediaKind.TV }.forEach { library ->
        val patterns = if (library.mediaKind == MediaKind.MOVIE) {
            FileNamePatterns("{Movie Title} ({Release Year})", "{Movie Title} ({Release Year})")
        } else {
            FileNamePatterns("{Series TitleYear}", "{Series Title} - S{season:00}E{episode:00}", seasonFolder = "Season {season}")
        }
        val names = json.encodeToString(LibraryImportSettings(patterns))
        send(admin, HttpMethod.Put, "library-imports/${library.id}", names).status shouldBe HttpStatusCode.OK
    }
    return admin
}

private suspend fun IntegrationTestScope.addViewer(
    admin: String,
    name: String = "viewer",
): String = signupInvited(admin, name, ContentAccess.All)

private suspend fun IntegrationTestScope.setMode(
    admin: String,
    mode: RequestMode,
) {
    val body = json.encodeToString(SettingChanges(listOf(SettingChange(ServerSettings.RequestMode.key, mode.name.lowercase()))))
    send(admin, HttpMethod.Put, "settings/values", body).status shouldBe HttpStatusCode.OK
}

private suspend fun IntegrationTestScope.ask(
    session: String,
    remoteId: String,
    scope: RequestScope? = null,
    status: HttpStatusCode = HttpStatusCode.Created,
): MediaRequest = post(session, "requests", CreateRequestBody(remoteId, scope), status)

private suspend fun IntegrationTestScope.approve(
    admin: String,
    vararg ids: Int,
): RequestsResult = post(admin, "requests/approve", ApproveRequestsBody(ids.toSet()), HttpStatusCode.Accepted)

private suspend fun IntegrationTestScope.awaitRequest(
    session: String,
    id: Int,
    progress: RequestProgress,
): MediaRequest =
    awaitValue("the request to be $progress") {
        graph.acquisitionTracker.wake()
        get<MediaRequest>(session, "requests/$id").takeIf { it.progress == progress }
    }

/** They are told a moment after the page shows it. */
private suspend fun IntegrationTestScope.awaitNews(
    session: String,
    id: Int,
    news: RequestNews,
): MediaRequest = awaitValue("the news $news") { get<MediaRequest>(session, "requests/$id").takeIf { it.news == news } }

/** As those who manage downloads see it. */
private suspend fun IntegrationTestScope.awaitReview(
    admin: String,
    state: RequestState,
    id: Int,
    isReady: (RequestToReview) -> Boolean = { true },
): RequestToReview =
    awaitValue("the request to be $state") {
        listOf("OPEN", "ACTIVE", "DONE")
            .flatMap { get<RequestsToReviewResponse>(admin, "requests/all?state=$it").requests }
            .find { id in it.ids }
            ?.takeIf { it.state == state && isReady(it) }
    }

/** The planned searches until the client has as many downloads. */
private suspend fun IntegrationTestScope.awaitDownload(
    program: FakeDownloadProgram,
    count: Int = 1,
): String {
    awaitValue("download $count in the client") {
        runPlannedSearches()
        program.requests.takeIf { it.size >= count }
    }
    program.requests shouldHaveSize count
    return "added-$count"
}

/** Whatever is planned or new, nothing is added to the client. */
private suspend fun IntegrationTestScope.checkNothingStarts(
    admin: String,
    program: FakeDownloadProgram,
) {
    val count = program.requests.size
    repeat(2) {
        graph.requestFollower.lookAtAll()
        runPlannedSearches()
        graph.nextRelease.run()
        send(admin, HttpMethod.Post, "admin/tasks/releases/start").status shouldBe HttpStatusCode.Accepted
        delay(1.seconds)
    }
    program.requests shouldHaveSize count
}

private fun FakeDownloadProgram.load(
    key: String,
    names: List<String>,
) {
    files[key] = names.mapIndexed { index, name -> ClientFile(index, name, FILE_SIZE.toLong()) }
    update(key, ClientDownloadState.DOWNLOADING) {
        folder = "/downloads"
        sizeBytes = names.size * FILE_SIZE.toLong()
        leftBytes = sizeBytes / 2
        isPrivate = false
    }
}

private fun FakeDownloadProgram.finish(
    fs: FileSystem,
    key: String,
) {
    files.getValue(key).forEach { file ->
        val path = fs.getPath("/downloads/${file.path}")
        path.parent.createDirectories()
        path.writeBytes(ByteArray(FILE_SIZE))
    }
    update(key, ClientDownloadState.SEEDING) { leftBytes = 0 }
}

private fun FileSystem.findVideos(): List<String> =
    getPath("/media")
        .walk()
        .filter { it.extension == "mkv" }
        .map { it.name }
        .sorted()
        .toList()

private suspend fun IntegrationTestScope.findDownloads(admin: String): List<AcquisitionInfo> =
    get<AcquisitionsResponse>(admin, "acquisitions").acquisitions

/** On the disk as well. */
private suspend fun IntegrationTestScope.deleteFiles(
    admin: String,
    id: MetadataId,
    which: (String) -> Boolean = { true },
) {
    val files = post<_, StorageFilesResponse>(admin, "storage/files", StorageFilesBody(listOf(id))).files.filter { which(it.path) }
    files shouldHaveSize 1
    post<_, StorageRemovalResponse>(admin, "storage/remove", StorageRemovalBody(files, deleteFiles = true)).removedFiles shouldBe 1
}

class RequestsIntegrationTest :
    FunSpec({
        test("a movie is requested, approved, downloaded and played, and its user sees how far it is") {
            val test = RequestTest()
            val program = test.program
            test.run {
                val admin = setUpDownloads()
                val viewer = addViewer(admin)
                get<RequestsResponse>(viewer, "requests").run {
                    requests.shouldBeEmpty()
                    canRequest shouldBe true
                }
                val asked = ask(viewer, MEMENTO)
                asked.progress shouldBe RequestProgress.WAITING_FOR_APPROVAL
                ask(viewer, MEMENTO, status = HttpStatusCode.OK).id shouldBe asked.id
                get<RequestsCount>(admin, "requests/count").waiting shouldBe 1
                send(viewer, HttpMethod.Post, "requests/approve", json.encodeToString(ApproveRequestsBody(setOf(asked.id))))
                    .status shouldBe HttpStatusCode.Forbidden
                checkNothingStarts(admin, program)
                test.sites.urls.none { "q=" in it && "Memento" in it } shouldBe true

                get<RequestReview>(admin, "requests/${asked.id}/review").run {
                    missingCount shouldBe 1
                    goneCount shouldBe 0
                    canChooseQuality shouldBe true
                }
                approve(admin, asked.id).failures.size shouldBe 0
                val key = awaitDownload(program)
                findDownloads(admin).single().run {
                    chosenBy shouldBe ChosenBy.SERVER
                    startedBy shouldBe AcquisitionStart.REQUEST
                    releaseTitle shouldBe BEST
                }
                // It isn't approved before its download has started.
                awaitRequest(viewer, asked.id, RequestProgress.STARTING).news.shouldBeNull()
                program.load(key, listOf("$BEST/$BEST.mkv"))
                awaitRequest(viewer, asked.id, RequestProgress.DOWNLOADING).run {
                    fraction shouldBe 0.5f
                    canPlay shouldBe false
                    canWithdraw shouldBe false
                }
                awaitReview(admin, RequestState.APPROVED, asked.id).issue.shouldBeNull()
                get<MediaRequest>(viewer, "requests/${asked.id}").news shouldBe RequestNews.APPROVED
                post<_, RequestsResult>(admin, "requests/deny", DenyRequestsBody(setOf(asked.id))).failures shouldBe
                    mapOf(asked.id to RequestProblem.DOWNLOAD_STARTED)

                program.finish(fs, key)
                val ready = awaitRequest(viewer, asked.id, RequestProgress.READY)
                ready.canPlay shouldBe true
                fs.findVideos() shouldBe listOf("Memento (2000).mkv")
                get<MovieResponse>(viewer, "media/${ready.metadataId}").mediaLinks shouldHaveSize 1
                awaitReview(admin, RequestState.AVAILABLE, asked.id).isGranted shouldBe false
                get<RequestsCount>(admin, "requests/count").waiting shouldBe 0

                awaitNews(viewer, asked.id, RequestNews.READY)
                val news = get<RequestsResponse>(viewer, "requests").requests.single()
                news.isUnseen shouldBe true
                val seen = json.encodeToString(SeenRequestsBody(setOf(news.id), checkNotNull(news.newsAt)))
                send(viewer, HttpMethod.Put, "requests/seen", seen).status shouldBe HttpStatusCode.NoContent
                get<MediaRequest>(viewer, "requests/${news.id}").isUnseen shouldBe false
                val text = send(viewer, HttpMethod.Get, "requests").bodyAsText()
                listOf("x264", "Secret", "/media", "admin").forEach { text shouldNotContain it }

                // It's here, so nothing else is downloaded.
                send(viewer, HttpMethod.Post, "requests", json.encodeToString(CreateRequestBody(MEMENTO)))
                    .read<RequestError>("requests", HttpStatusCode.Conflict)
                    .problem shouldBe RequestProblem.ALREADY_HERE
                checkNothingStarts(admin, program)
            }
        }

        test("an approver chooses the release, and the request is only approved once it loads") {
            val test = RequestTest()
            val program = test.program
            // Another one would be the next to try.
            test.sites.torrents = listOf(torrent(1, BEST))
            test.run {
                val admin = setUpDownloads()
                val viewer = addViewer(admin)
                val id = ask(viewer, MEMENTO).id

                suspend fun search(): ReleaseSearchInfo {
                    val target = post<_, RequestTarget>(admin, "requests/target", RequestTargetBody(setOf(id))).target
                    val started = post<_, ReleaseSearchInfo>(admin, "releases/searches", SearchReleasesBody(target))
                    return awaitValue("the end of the search") {
                        get<ReleaseSearchInfo>(admin, "releases/searches/${started.id}").takeUnless { it.isRunning }
                    }
                }

                suspend fun choose(
                    search: ReleaseSearchInfo,
                    title: String,
                ) = DownloadReleaseBody(search.releases.single { it.title == title }.id, requestIds = setOf(id)).let {
                    send(admin, HttpMethod.Post, "releases/searches/${search.id}/download", json.encodeToString(it))
                }

                // Looking at the releases decides nothing.
                search().releases shouldHaveSize 1
                checkNothingStarts(admin, program)
                awaitReview(admin, RequestState.OPEN, id).issue.shouldBeNull()

                choose(search(), BEST).status shouldBe HttpStatusCode.OK
                awaitReview(admin, RequestState.STARTING, id).isGranted shouldBe false
                // A program instead of a movie.
                program.load(awaitDownload(program), listOf("$BEST/$BEST.mkv.exe"))
                program.update("added-1", ClientDownloadState.DOWNLOADING) { leftBytes = sizeBytes }
                awaitValue("the download to fail") {
                    graph.acquisitionTracker.wake()
                    findDownloads(admin).single().takeIf { it.state == AcquisitionState.FAILED }
                }
                graph.nextRelease.run()
                awaitReview(admin, RequestState.OPEN, id) { it.issue == RequestIssue.DOWNLOAD_FAILED }
                get<MediaRequest>(viewer, "requests/$id").news.shouldBeNull()
                test.sites.torrents = listOf(torrent(2, SECOND))
                checkNothingStarts(admin, program)

                choose(search(), SECOND).status shouldBe HttpStatusCode.OK
                val key = awaitDownload(program, 2)
                program.load(key, listOf("$SECOND/$SECOND.mkv"))
                awaitReview(admin, RequestState.APPROVED, id)
                get<MediaRequest>(viewer, "requests/$id").news shouldBe RequestNews.APPROVED
                program.finish(fs, key)
                awaitRequest(viewer, id, RequestProgress.READY)
                fs.findVideos() shouldBe listOf("Memento (2000).mkv")
            }
        }

        test("nothing is downloaded after a denial, also not by hand for the request") {
            val test = RequestTest()
            test.run {
                val admin = setUpDownloads()
                val viewer = addViewer(admin)
                val other = addViewer(admin, "other")
                val id = ask(viewer, MEMENTO).id
                val target = post<_, RequestTarget>(admin, "requests/target", RequestTargetBody(setOf(id))).target
                val search = post<_, ReleaseSearchInfo>(admin, "releases/searches", SearchReleasesBody(target))
                awaitValue("the end of the search") {
                    get<ReleaseSearchInfo>(admin, "releases/searches/${search.id}").takeUnless { it.isRunning }
                }
                // It was looked for already.
                approve(admin, id).failures.size shouldBe 0
                post<_, RequestsResult>(admin, "requests/deny", DenyRequestsBody(setOf(id), " Too long ")).failures.size shouldBe 0
                checkNothingStarts(admin, test.program)
                val release = get<ReleaseSearchInfo>(admin, "releases/searches/${search.id}").releases.first()
                val body = json.encodeToString(DownloadReleaseBody(release.id, requestIds = setOf(id)))
                send(admin, HttpMethod.Post, "releases/searches/${search.id}/download", body)
                    .read<RequestError>("download", HttpStatusCode.Conflict)
                    .problem shouldBe RequestProblem.ALREADY_DECIDED
                approve(admin, id).failures shouldBe mapOf(id to RequestProblem.ALREADY_DECIDED)
                checkNothingStarts(admin, test.program)
                test.program.requests.shouldBeEmpty()

                get<MediaRequest>(viewer, "requests/$id").run {
                    progress shouldBe RequestProgress.DENIED
                    news shouldBe RequestNews.DENIED
                    answer shouldBe "Too long"
                }
                get<RequestsResponse>(other, "requests").requests.shouldBeEmpty()
                val again = ask(viewer, MEMENTO)
                again.progress shouldBe RequestProgress.WAITING_FOR_APPROVAL
                awaitReview(admin, RequestState.OPEN, again.id).earlierAnswer shouldBe "Too long"
                send(viewer, HttpMethod.Delete, "requests/${again.id}").status shouldBe HttpStatusCode.NoContent
                checkNothingStarts(admin, test.program)
            }
        }

        test("with Auto download it goes on by itself after restarts, but a deleted movie waits for somebody") {
            TestStorage().use { storage ->
                val test = RequestTest(storage)
                val program = test.program
                test.sites.torrents = emptyList()
                lateinit var admin: String
                lateinit var viewer: String
                var id = 0
                test.run {
                    admin = setUpDownloads()
                    viewer = addViewer(admin)
                    setMode(admin, RequestMode.AUTOMATIC)
                    id = ask(viewer, MEMENTO).also { it.isPromised shouldBe true }.id
                    awaitValue("the search") {
                        runPlannedSearches()
                        get<MediaRequest>(viewer, "requests/$id").takeIf { it.progress == RequestProgress.NOT_FOUND_YET }
                    }
                    awaitReview(admin, RequestState.STARTING, id) { it.issue == RequestIssue.NOTHING_FOUND }
                    // Nobody has to do anything.
                    get<RequestsCount>(admin, "requests/count").waiting shouldBe 0
                }
                test.sites.torrents = listOf(torrent(1, BEST))
                test.run {
                    send(admin, HttpMethod.Post, "admin/tasks/releases/start").status shouldBe HttpStatusCode.Accepted
                    program.load(awaitDownload(program), listOf("$BEST/$BEST.mkv"))
                    awaitRequest(viewer, id, RequestProgress.DOWNLOADING).news.shouldBeNull()
                }
                program.finish(storage.fs, "added-1")
                var movie = MetadataId("")
                var next = 0
                test.run {
                    val ready = awaitRequest(viewer, id, RequestProgress.READY)
                    awaitNews(viewer, id, RequestNews.READY)
                    movie = checkNotNull(ready.metadataId)
                    program.requests shouldHaveSize 1
                    fs.findVideos() shouldHaveSize 1

                    deleteFiles(admin, movie)
                    fs.findVideos().shouldBeEmpty()
                    test.sites.torrents = listOf(torrent(2, SECOND))
                    checkNothingStarts(admin, program)
                    val again = ask(viewer, MEMENTO)
                    next = again.id
                    again.progress shouldBe RequestProgress.WAITING_FOR_APPROVAL
                    awaitReview(admin, RequestState.OPEN, next).run {
                        issue shouldBe RequestIssue.WAS_DELETED
                        needsApproval shouldBe true
                    }
                    get<RequestsCount>(admin, "requests/count").waiting shouldBe 1
                    get<RequestReview>(admin, "requests/$next/review").goneCount shouldBe 1
                    setMode(admin, RequestMode.APPROVE)
                    setMode(admin, RequestMode.AUTOMATIC)
                    checkNothingStarts(admin, program)
                }
                test.run {
                    checkNothingStarts(admin, program)
                    awaitReview(admin, RequestState.OPEN, next).issue shouldBe RequestIssue.WAS_DELETED
                    approve(admin, next).failures.size shouldBe 0
                }
                // Stopped right after the approval.
                test.run {
                    val key = awaitDownload(program, 2)
                    program.load(key, listOf("$SECOND/$SECOND.mkv"))
                    awaitRequest(viewer, next, RequestProgress.DOWNLOADING)
                    awaitNews(viewer, next, RequestNews.APPROVED)
                    program.finish(fs, key)
                    awaitRequest(viewer, next, RequestProgress.READY).metadataId shouldBe movie
                    fs.findVideos() shouldHaveSize 1
                }
            }
        }

        test("the latest season is downloaded first and all episodes later, without the present files") {
            val test = RequestTest()
            val program = test.program
            test.sites.torrents = packs(1..2)
            test.run {
                val admin = setUpDownloads()
                val viewer = addViewer(admin)
                setMode(admin, RequestMode.AUTOMATIC)

                suspend fun loadSeason(
                    season: Int,
                    key: String,
                ) {
                    val names = (1..EPISODES).map { "${pack(season)}/The.Pitt.S0${season}E0$it.1080p.WEB-DL.x264-PACK.mkv" }
                    program.load(key, names)
                    awaitValue("the start of season $season") {
                        graph.acquisitionTracker.wake()
                        findDownloads(admin).find { it.releaseTitle == pack(season) && it.state == AcquisitionState.DOWNLOADING }
                    }
                    program.finish(fs, key)
                }

                val latest = ask(viewer, THE_PITT)
                latest.season shouldBe 2
                loadSeason(2, awaitDownload(program))
                awaitRequest(viewer, latest.id, RequestProgress.READY).run {
                    listOf(hereCount, dueCount) shouldBe listOf(2, 2)
                    canPlay shouldBe true
                }
                val present = listOf("The Pitt - S02E01.mkv", "The Pitt - S02E02.mkv")
                fs.findVideos() shouldBe present
                val path = fs.getPath("/media").walk().first { it.name == present.first() }
                val modifiedAt = path.getLastModifiedTime()
                checkNothingStarts(admin, program)

                val all = ask(viewer, THE_PITT, RequestScope.ALL_EPISODES)
                all.season.shouldBeNull()
                all.hereCount shouldBe 2
                all.dueCount shouldBe 4
                loadSeason(1, awaitDownload(program, 2))
                awaitRequest(viewer, all.id, RequestProgress.READY).hereCount shouldBe 4
                fs.findVideos() shouldBe (1..2).flatMap { season -> (1..EPISODES).map { "The Pitt - S0${season}E0$it.mkv" } }
                path.getLastModifiedTime() shouldBe modifiedAt

                // One of them was deleted, so the whole request of somebody else waits.
                val show = checkNotNull(get<MediaRequest>(viewer, "requests/${all.id}").metadataId)
                deleteFiles(admin, show) { "S02E01" in it }
                test.sites.torrents = listOf(showTorrent(20, "The.Pitt.S02E01.1080p.WEB-DL.x264-LATER"))
                checkNothingStarts(admin, program)
                val other = ask(addViewer(admin, "other"), THE_PITT, RequestScope.ALL_EPISODES)
                other.progress shouldBe RequestProgress.WAITING_FOR_APPROVAL
                awaitReview(admin, RequestState.OPEN, other.id).issue shouldBe RequestIssue.WAS_DELETED
                get<RequestReview>(admin, "requests/${other.id}/review").run {
                    goneCount shouldBe 1
                    missingCount shouldBe 1
                }
                checkNothingStarts(admin, program)
                approve(admin, other.id).failures.size shouldBe 0
                awaitDownload(program, 3)
                program.requests.last().name shouldBe "The.Pitt.S02E01.1080p.WEB-DL.x264-LATER"
            }
        }

        test("those who manage downloads get what they ask for without asking anybody, and only one download for two") {
            val test = RequestTest()
            test.run {
                val admin = setUpDownloads()
                val viewer = addViewer(admin)
                val waiting = ask(viewer, MEMENTO)
                val own = ask(admin, MEMENTO)
                own.isPromised shouldBe true
                val key = awaitDownload(test.program)
                test.program.load(key, listOf("$BEST/$BEST.mkv"))
                awaitRequest(admin, own.id, RequestProgress.DOWNLOADING)
                // What they wait for loads, so the other request needs nobody anymore.
                awaitReview(admin, RequestState.APPROVED, waiting.id)
                get<MediaRequest>(viewer, "requests/${waiting.id}").news shouldBe RequestNews.APPROVED
                test.program.finish(fs, key)
                awaitRequest(viewer, waiting.id, RequestProgress.READY)
                checkNothingStarts(admin, test.program)
                test.program.requests shouldHaveSize 1
            }
        }
    })
