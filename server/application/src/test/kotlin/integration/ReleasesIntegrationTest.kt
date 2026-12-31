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
import anystream.acquisition.download.DownloadClientStatus
import anystream.db.AcquisitionDao
import anystream.db.TestLibrary
import anystream.json
import anystream.library.files.MeasuredFile
import anystream.metadata.testing.WireFixtures
import anystream.models.AcquisitionId
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionStart
import anystream.models.AcquisitionState
import anystream.models.AutomationMode
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.DownloadClientType
import anystream.models.ImportFolder
import anystream.models.ImportProgram
import anystream.models.ImportSourceId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.MonitoringRule
import anystream.models.Permission
import anystream.models.ProviderProblem
import anystream.models.RefusalReason
import anystream.models.ReleaseProviderId
import anystream.models.SearchCategory
import anystream.models.StreamEncoding
import anystream.models.StreamEncodingId
import anystream.models.StreamEncodingType
import anystream.models.SuggestReason
import anystream.models.WantedState
import anystream.models.api.API_KEY_HEADER
import anystream.models.api.AcquisitionDetails
import anystream.models.api.AcquisitionError
import anystream.models.api.AcquisitionInfo
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AcquisitionTarget
import anystream.models.api.AcquisitionsResponse
import anystream.models.api.AddWantedBody
import anystream.models.api.AutomationInfo
import anystream.models.api.AutomationPreview
import anystream.models.api.BlockedReleasesResponse
import anystream.models.api.ConnectProgramBody
import anystream.models.api.CreateApiKeyBody
import anystream.models.api.CreateApiKeyResponse
import anystream.models.api.DownloadClientBody
import anystream.models.api.DownloadClientSettings
import anystream.models.api.DownloadReleaseBody
import anystream.models.api.FileNamePatterns
import anystream.models.api.FoundRelease
import anystream.models.api.HandOverBody
import anystream.models.api.HealthCheck
import anystream.models.api.HealthStatus
import anystream.models.api.ImportProgramBody
import anystream.models.api.LibraryImportSettings
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MonitoringPreview
import anystream.models.api.MovieResponse
import anystream.models.api.NewReleaseProviderBody
import anystream.models.api.PolicyChoice
import anystream.models.api.PolicyItem
import anystream.models.api.PreviewProgramBody
import anystream.models.api.ProgramConnectionInfo
import anystream.models.api.ProgramHandoverInfo
import anystream.models.api.ProgramPreview
import anystream.models.api.ProgramSourcesResponse
import anystream.models.api.QualityProfilesResponse
import anystream.models.api.RELEASE_SEARCH_LENGTH_MAX
import anystream.models.api.ReleasePolicy
import anystream.models.api.ReleaseProviderBody
import anystream.models.api.ReleaseProviderCheck
import anystream.models.api.ReleaseProviderInfo
import anystream.models.api.ReleaseProviderSettings
import anystream.models.api.ReleaseProvidersResponse
import anystream.models.api.ReleaseSearchInfo
import anystream.models.api.SavePolicyBody
import anystream.models.api.SearchNowResponse
import anystream.models.api.SearchReleasesBody
import anystream.models.api.SearchWantedBody
import anystream.models.api.SearchableProvidersResponse
import anystream.models.api.SearchedProviderState
import anystream.models.api.ServerTask
import anystream.models.api.StorageFilesBody
import anystream.models.api.StorageFilesResponse
import anystream.models.api.StorageRemovalBody
import anystream.models.api.StorageRemovalResponse
import anystream.models.api.TvShowResponse
import anystream.models.api.TvShowsResponse
import anystream.models.api.UpdateAutomationBody
import anystream.models.api.UpdateMonitoringBody
import anystream.models.api.WantedEpisodeItem
import anystream.models.api.WantedEpisodesResponse
import anystream.models.api.WantedKey
import anystream.models.api.WantedListResponse
import anystream.models.api.WantedStatus
import anystream.models.api.WantedTitleInfo
import anystream.models.api.WantedVersion
import anystream.service.acquisition.FakeDownloadClients
import anystream.service.acquisition.FakeDownloadProgram
import anystream.service.imports.programs.FakeEpisode
import anystream.service.imports.programs.FakeFile
import anystream.service.imports.programs.FakeMovie
import anystream.service.imports.programs.FakeRadarr
import anystream.service.imports.programs.FakeShow
import anystream.service.imports.programs.FakeSonarr
import anystream.service.imports.programs.RADARR
import anystream.service.imports.programs.RADARR_KEY
import anystream.service.imports.programs.SONARR
import anystream.service.imports.programs.SONARR_KEY
import anystream.settings.ServerSettings
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.ThrowableProxyUtil
import ch.qos.logback.core.AppenderBase
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.call.body
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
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
import io.ktor.http.headersOf
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory
import java.nio.file.FileSystem
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.walk
import kotlin.io.path.writeBytes
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val LIBRARIES = """
/media
├── [Movies]
└── [TV]
"""
private const val KEY = "0123secretkey"
private const val IMPORTS = "admin/program-imports"
private const val MEMENTO = "wire:movie:77"
private const val MEGABYTE = 1024 * 1024
private const val BEST = "Memento.2000.1080p.BluRay.x264-BEST"
private const val SECOND = "Memento.2000.1080p.WEB-DL.x264-SECOND"
private const val MOVIE_CATEGORY = 207
private const val SHOW_CATEGORY = 208
private const val PITT_EPISODES = 5
private const val PITT_FOLDER = "/media/TV/The Pitt (2025)/Season 1"
private const val OTHER = "Hidden.Movie.2020.1080p.BluRay.x264-GROUP"
private val PIRATE_BAY = ReleaseProviderId("piratebay")
private val NZBGEEK = ReleaseProviderId("nzbgeek")
private val RUNTIME = 10.minutes

/** The disk of the tests is smaller than what usually stays free. */
internal val NO_KEPT_SPACE = mapOf(ServerSettings.KeptFreeSpace.key to "0")

/** Parts of links, also of the trackers that the search adds. */
private val SECRETS = listOf(KEY, "magnet:", "btih", "announce", "t=get", "right password", "right key")
private val NAMES = LibraryImportSettings(FileNamePatterns("{Movie Title} ({Release Year})", "{Movie Title} ({Release Year})"))

private fun hash(number: Int): String = number.toString(16).padStart(40, 'a')

internal fun torrent(
    number: Int,
    name: String,
    seeders: Int = 20,
    size: Long = 500_000_000,
    category: Int = MOVIE_CATEGORY,
    addedAt: Long = 1_700_000_000,
): String =
    """{"id":"$number","name":"$name","info_hash":"${hash(number).uppercase()}","leechers":"1","seeders":"$seeders","num_files":"1",
        "size":"$size","username":"someone","added":"$addedAt","status":"vip","category":"$category"}"""

/** Of a show, and newer than the episodes of the fixture. */
internal fun showTorrent(
    number: Int,
    name: String,
    size: Long = 500_000_000,
): String = torrent(number, name, size = size, category = SHOW_CATEGORY, addedAt = 1_760_000_000)

private const val EMPTY = """[{"id":"0","name":"No results","info_hash":"0000000000000000000000000000000000000000"}]"""

private fun nzb(name: String): String {
    val link = "https://nzb.test/api?t=get&amp;id=abc&amp;apikey=$KEY"
    return """<?xml version="1.0"?><rss version="2.0" xmlns:newznab="http://www.newznab.com/DTD/2010/feeds/attributes/"><channel>
        <item><title>$name</title><guid>https://nzb.test/details/abc?apikey=$KEY</guid><link>$link</link>
        <comments>https://nzb.test/details/abc?apikey=$KEY</comments>
        <enclosure url="$link" length="500000000" type="application/x-nzb"/><newznab:attr name="category" value="2040"/>
        </item></channel></rss>"""
}

private const val REFUSED = """<?xml version="1.0"?><error code="100" description="Incorrect user credentials"/>"""

/** Both sites, with answers that a test chooses. */
internal class FakeSites {
    val urls = CopyOnWriteArrayList<String>()

    @Volatile
    var torrents = listOf(torrent(1, BEST), torrent(2, SECOND), torrent(3, OTHER))

    @Volatile
    var isDown = false

    val handler: ExternalHttpHandler = { request ->
        val address = request.url.toString()
        when (request.url.host) {
            "apibay.org" -> {
                urls += address
                if (isDown) respondError(HttpStatusCode.Forbidden) else respond(torrents.joinToString(",", "[", "]").ifEmptyList())
            }

            "api.nzbgeek.info" -> {
                urls += address
                respond(if (request.url.parameters["apikey"] == KEY) nzb(BEST) else REFUSED)
            }

            "nzb.test" -> {
                urls += address
                respond("""<?xml version="1.0"?><nzb xmlns="http://www.newzbin.com/DTD/2003/nzb"></nzb>""")
            }

            else -> {
                null
            }
        }
    }

    private fun String.ifEmptyList() = if (this == "[]") EMPTY else this
}

/** Everything that is logged, except by the client of the tests, which writes what it sends and receives. */
internal class LogRecorder : AppenderBase<ILoggingEvent>() {
    private val lines = CopyOnWriteArrayList<String>()

    override fun append(event: ILoggingEvent) {
        if (event.loggerName.startsWith("io.ktor.client")) return
        lines += event.formattedMessage + event.throwableProxy?.let(ThrowableProxyUtil::asString).orEmpty()
    }

    fun find(text: String): List<String> = lines.filter { text in it }
}

internal suspend fun recordLogs(block: suspend () -> Unit): LogRecorder {
    val root = LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as Logger
    val present = root.level
    val recorder = LogRecorder().apply {
        context = root.loggerContext
        start()
    }
    root.level = Level.DEBUG
    root.addAppender(recorder)
    try {
        block()
    } finally {
        root.detachAppender(recorder)
        root.level = present
    }
    return recorder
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

private suspend fun IntegrationTestScope.send(
    session: String,
    method: HttpMethod,
    path: String,
    body: String? = null,
): HttpResponse {
    val response = client.request("/api/$path") {
        this.method = method
        withSession(session)
        if (body != null) {
            contentType(ContentType.Application.Json)
            setBody(body)
        }
    }
    val text = response.bodyAsText()
    withClue("${method.value} $path") { SECRETS.forEach { text shouldNotContain it } }
    return response
}

private suspend inline fun <reified T : Any> IntegrationTestScope.get(
    session: String,
    path: String,
): T {
    val response = send(session, HttpMethod.Get, path)
    withClue(path) { response.status shouldBe HttpStatusCode.OK }
    return json.decodeFromString(response.bodyAsText())
}

private suspend fun HttpResponse.shouldFailWith(
    expected: HttpStatusCode,
    problem: AcquisitionProblem,
) {
    status shouldBe expected
    body<AcquisitionError>().problem shouldBe problem
}

/** Like an older app, which doesn't know accounts and also adds sites this way. */
internal fun createOldBody(
    settings: ReleaseProviderSettings = ReleaseProviderSettings(isEnabled = true),
    key: String? = null,
): String = JsonObject(json.encodeToJsonElement(ReleaseProviderBody(settings, key)).jsonObject - "credentials").toString()

internal suspend fun IntegrationTestScope.saveSite(
    session: String,
    id: ReleaseProviderId = PIRATE_BAY,
    settings: ReleaseProviderSettings = ReleaseProviderSettings(isEnabled = true),
    key: String? = null,
): HttpResponse = send(session, HttpMethod.Put, "release-providers/$id", createOldBody(settings, key))

private suspend fun IntegrationTestScope.createClient(
    session: String,
    type: DownloadClientType = DownloadClientType.QBITTORRENT,
) {
    val isTorrentClient = type == DownloadClientType.QBITTORRENT
    val settings = DownloadClientSettings(type = type, name = type.name, url = "http://client.test:8080", username = "admin")
    val body = DownloadClientBody(settings, secret = if (isTorrentClient) "right password" else "right key")
    send(session, HttpMethod.Post, "download-clients", json.encodeToString(body)).status shouldBe HttpStatusCode.OK
}

/** Adds the movie with everything that an import needs. */
private suspend fun IntegrationTestScope.addMemento(
    session: String,
    isMonitored: Boolean = false,
): MetadataId {
    val library = listLibraries(session).single { it.mediaKind == MediaKind.MOVIE }.id
    val body = json.encodeToString(AddWantedBody(MEMENTO, WantedVersion(libraryId = library, isMonitored = isMonitored)))
    val response = send(session, HttpMethod.Post, "wanted", body)
    response.status shouldBe HttpStatusCode.OK
    val id = response.body<WantedTitleInfo>().metadataId
    awaitRefreshedTitles()
    // The files of the tests can't be as large as those of a whole movie.
    db.execute("UPDATE metadata SET runtime = ? WHERE id = ?", RUNTIME.toIsoString(), id.value)
    send(session, HttpMethod.Put, "library-imports/$library", json.encodeToString(NAMES)).status shouldBe HttpStatusCode.OK
    return id
}

private suspend fun IntegrationTestScope.startSearch(
    session: String,
    body: SearchReleasesBody,
): HttpResponse = send(session, HttpMethod.Post, "releases/searches", json.encodeToString(body))

/** Until all sites have answered. */
private suspend fun IntegrationTestScope.search(
    session: String,
    body: SearchReleasesBody,
): ReleaseSearchInfo {
    val started = startSearch(session, body)
    started.status shouldBe HttpStatusCode.OK
    val id = started.body<ReleaseSearchInfo>().id
    return awaitValue("the end of the search") { get<ReleaseSearchInfo>(session, "releases/searches/$id").takeUnless { it.isRunning } }
}

private fun ReleaseSearchInfo.find(title: String): FoundRelease = releases.single { it.title == title }

private suspend fun IntegrationTestScope.download(
    session: String,
    search: ReleaseSearchInfo,
    body: DownloadReleaseBody,
): HttpResponse = send(session, HttpMethod.Post, "releases/searches/${search.id}/download", json.encodeToString(body))

private suspend fun IntegrationTestScope.awaitDetails(
    session: String,
    id: AcquisitionId,
    state: AcquisitionState,
): AcquisitionDetails =
    awaitValue("the state $state") {
        graph.acquisitionTracker.wake()
        get<AcquisitionDetails>(session, "acquisitions/$id").takeIf { it.acquisition.state == state }
    }

private suspend fun FakeDownloadProgram.awaitDownload(count: Int): String {
    awaitValue("download $count in the client") { requests.takeIf { it.size >= count } }
    return "added-$count"
}

/** Without it nothing starts by itself. */
internal fun FakeDownloadProgram.withSpace() = apply { status = DownloadClientStatus("5.1.0").apply { freeBytes = 1_000_000_000_000 } }

private fun FakeDownloadProgram.startLoading(
    id: String,
    file: String,
    /** Nothing is loaded before the server has looked at the files. */
    isNew: Boolean = false,
) {
    files[id] = listOf(ClientFile(0, file, 16L * MEGABYTE))
    update(id, ClientDownloadState.DOWNLOADING) {
        folder = "/downloads"
        sizeBytes = 16L * MEGABYTE
        leftBytes = if (isNew) sizeBytes else sizeBytes / 2
        isPrivate = false
    }
}

private fun FakeDownloadProgram.finishLoading(
    fs: FileSystem,
    id: String,
    file: String,
) {
    val path = fs.getPath("/downloads/$file")
    path.parent.createDirectories()
    path.writeBytes(ByteArray(16 * MEGABYTE))
    update(id, ClientDownloadState.SEEDING) { leftBytes = 0 }
}

private suspend fun IntegrationTestScope.setMode(
    session: String,
    mode: AutomationMode,
    includesMissing: Boolean = false,
) {
    val body = json.encodeToString(UpdateAutomationBody(mode, includesMissing))
    send(session, HttpMethod.Put, "automation", body).status shouldBe HttpStatusCode.OK
}

/** Until it's done. */
private suspend fun IntegrationTestScope.runTask(
    session: String,
    id: String,
) {
    suspend fun find() = get<List<ServerTask>>(session, "admin/tasks").single { it.id == id }
    val last = find().lastStartedAt
    send(session, HttpMethod.Post, "admin/tasks/$id/start").status shouldBe HttpStatusCode.Accepted
    awaitValue("the end of the task") { find().takeIf { it.lastStartedAt != last && !it.isRunning } }.problem.shouldBeNull()
}

private suspend fun IntegrationTestScope.findStatus(
    session: String,
    movie: MetadataId,
): WantedStatus =
    get<WantedTitleInfo>(session, "wanted/$movie")
        .versions
        .single()
        .status
        .shouldNotBeNull()

private suspend fun IntegrationTestScope.awaitWanted(
    session: String,
    movie: MetadataId,
    state: WantedState,
): WantedStatus = awaitValue("the state $state") { findStatus(session, movie).takeIf { it.state == state } }

/** Another movie with everything else of the only one that is recorded. */
private fun mementoAs(
    id: Int,
    title: String,
): String =
    checkNotNull(WireFixtures::class.java.getResource("/wire/movie-memento.json"))
        .readText()
        .replace("\"tmdbId\": 77,", "\"tmdbId\": $id,")
        .replace("tt0209144", "tt00000$id")
        .replace("\"Memento\"", "\"$title\"")

/** The show with a single season, so that its files need little memory. */
private val PITT: JsonObject = run {
    val text = checkNotNull(WireFixtures::class.java.getResource("/wire/tv-pitt.json")).readText()
    val show = Json.parseToJsonElement(text).jsonObject
    val season = show
        .getValue("seasons")
        .jsonArray
        .first()
        .jsonObject
    val episodes = JsonArray(season.getValue("episodes").jsonArray.take(PITT_EPISODES))
    JsonObject(show + ("seasons" to JsonArray(listOf(JsonObject(season + ("episodes" to episodes))))))
}

private val pittHandler: ExternalHttpHandler = { request ->
    if (request.url.encodedPath == "/tv/250307") {
        respond("$PITT", headers = headersOf(HttpHeaders.ContentType, "application/json"))
    } else {
        null
    }
}

/** What Sonarr knows about it. The first episode has a file on both sides, and the third one only there. */
private fun pittOfSonarr(size: Long): FakeShow {
    val season = PITT
        .getValue("seasons")
        .jsonArray
        .single()
        .jsonObject
    val folder = "/tv/The Pitt (2025)"
    return FakeShow(
        tvdbId = 448176,
        tmdbId = 250307,
        title = "The Pitt",
        path = folder,
        episodes = season.getValue("episodes").jsonArray.map { it.jsonObject }.map { episode ->
            val number = episode.getValue("episodeNumber").jsonPrimitive.int
            FakeEpisode(
                season = 1,
                number = number,
                isMonitored = number <= 3,
                fileId = mapOf(1 to 5, 3 to 7)[number],
                title = episode.getValue("title").jsonPrimitive.content,
                airsOn = LocalDate.parse(
                    episode
                        .getValue("airDate")
                        .jsonPrimitive.content
                        .take(10),
                ),
            )
        },
        files = listOf(
            FakeFile(5, "$folder/Season 1/The Pitt - S01E01 - 7.mkv", size, sceneName = "The.Pitt.S01E01.1080p.WEB-DL.x264-GROUP"),
            FakeFile(7, "$folder/Season 1/The Pitt - S01E03 - 9.mkv", 5, sceneName = "The.Pitt.S01E03.1080p.WEB-DL.x264-GROUP"),
        ),
    )
}

/** The show once it has its seasons, whose episodes are as short as the files of the tests. */
private suspend fun IntegrationTestScope.awaitPitt(session: String): MetadataId {
    val library = waitForLibrary(MediaKind.TV, session)
    val id = get<TvShowsResponse>(session, "library/${library.id}").tvShows.single().id
    awaitValue("the seasons") { get<TvShowResponse>(session, "media/$id").takeIf { it.seasons.isNotEmpty() } }
    awaitRefreshedTitles()
    db.execute("UPDATE metadata SET runtime = ?", RUNTIME.toIsoString())
    return id
}

/** The states of the episodes by their numbers. */
private suspend fun IntegrationTestScope.findEpisodes(
    session: String,
    show: MetadataId,
): Map<Int, WantedEpisodeItem> = get<WantedEpisodesResponse>(session, "wanted/$show/episodes?season=1").items.associateBy { it.number }

/** The planned searches, which would begin some minutes after the start of the server. */
internal suspend fun IntegrationTestScope.runPlannedSearches() {
    repeat(20) { if (!graph.searchPlanner.run()) return }
    error("The searches have no end")
}

private fun FileSystem.findEpisodeFiles() =
    getPath("/media/TV")
        .walk()
        .filter { it.extension == "mkv" }
        .map { it.toString() }
        .sorted()
        .toList()

private fun FileSystem.findVideos() = getPath("/media/Movies").walk().filter { it.extension == "mkv" }.toList()

class ReleasesIntegrationTest :
    FunSpec({
        test("a chosen release has a program in it, so it's blocked and the next one is imported") {
            val sites = FakeSites()
            val programs = FakeDownloadClients()
            val program = programs.qBittorrent
            val logs = recordLogs {
                integrationTest(LIBRARIES, downloadClients = programs, httpHandler = sites.handler, measure = { measured() }) {
                    val admin = signupAdmin()
                    createClient(admin)
                    val movie = addMemento(admin)
                    saveSite(admin).status shouldBe HttpStatusCode.OK

                    val found = search(admin, SearchReleasesBody(AcquisitionTarget(movie)))
                    found.providers.single().run {
                        id shouldBe PIRATE_BAY
                        state shouldBe SearchedProviderState.DONE
                        resultCount shouldBe 3
                    }
                    found.releases.map { it.title } shouldBe listOf(BEST, SECOND, OTHER)
                    found.find(BEST).run {
                        withClue(refusals) { isAccepted.shouldBeTrue() }
                        quality shouldBe "1080p Blu-ray"
                        items shouldBe listOf(movie)
                    }
                    found.find(OTHER).refusals.map { it.reason } shouldContain RefusalReason.OTHER_TITLE

                    val response = download(admin, found, DownloadReleaseBody(found.find(BEST).id))
                    response.status shouldBe HttpStatusCode.OK
                    val first = response.body<AcquisitionInfo>()
                    first.startedBy shouldBe AcquisitionStart.SEARCH_RESULT
                    download(admin, found, DownloadReleaseBody(found.find(BEST).id)).status shouldBe HttpStatusCode.Conflict

                    program.startLoading(program.awaitDownload(1), "$BEST/$BEST.mkv.exe", isNew = true)
                    val failed = awaitDetails(admin, first.id, AcquisitionState.FAILED).acquisition
                    failed.reason shouldBe AcquisitionReason.DANGEROUS_FILE

                    val key = program.awaitDownload(2)
                    val next = awaitValue("the next release") {
                        get<AcquisitionsResponse>(admin, "acquisitions").acquisitions.singleOrNull()
                    }
                    next.previousId shouldBe first.id
                    next.releaseTitle shouldBe SECOND
                    next.startedBy shouldBe AcquisitionStart.NEXT_RELEASE
                    fs.findVideos().shouldBeEmpty()
                    program.startLoading(key, "$SECOND/$SECOND.mkv")
                    awaitDetails(admin, next.id, AcquisitionState.DOWNLOADING)
                    program.finishLoading(fs, key, "$SECOND/$SECOND.mkv")
                    awaitDetails(admin, next.id, AcquisitionState.SEEDING)
                    fs.findVideos() shouldHaveSize 1
                    program.requests shouldHaveSize 2

                    // Nobody can download it anymore, also not on purpose or without a title.
                    val again = search(admin, SearchReleasesBody(AcquisitionTarget(movie)))
                    again.find(BEST).run {
                        canDownload.shouldBeFalse()
                        refusals.map { it.reason } shouldContain RefusalReason.DANGEROUS_FILE
                    }
                    again.find(SECOND).refusals.map { it.reason } shouldContain RefusalReason.ALREADY_IMPORTED
                    download(admin, again, DownloadReleaseBody(again.find(BEST).id, ignoresRefusals = true))
                        .shouldFailWith(HttpStatusCode.Conflict, AcquisitionProblem.RELEASE_REFUSED)
                    val unlinked = search(admin, SearchReleasesBody(text = "memento"))
                    download(admin, unlinked, DownloadReleaseBody(unlinked.find(BEST).id))
                        .shouldFailWith(HttpStatusCode.Conflict, AcquisitionProblem.RELEASE_REFUSED)
                    val blocked = get<BlockedReleasesResponse>(admin, "blocked-releases").releases.single()
                    blocked.releaseTitle shouldBe BEST
                    send(admin, HttpMethod.Delete, "blocked-releases/${blocked.id}").status shouldBe HttpStatusCode.NoContent
                    get<BlockedReleasesResponse>(admin, "blocked-releases").releases.shouldBeEmpty()
                }
            }
            listOf("magnet:", "btih", "announce").forEach { logs.find(it).shouldBeEmpty() }
        }

        test("a new release is only suggested until somebody wants downloads, and a deleted movie doesn't come back") {
            val sites = FakeSites()
            sites.torrents = emptyList()
            val programs = FakeDownloadClients()
            val program = programs.qBittorrent.withSpace()
            integrationTest(
                LIBRARIES,
                downloadClients = programs,
                httpHandler = sites.handler,
                measure = { measured() },
                timeout = 120.seconds,
            ) {
                val admin = signupAdmin()
                createClient(admin)
                graph.settingsDao.save(NO_KEPT_SPACE)
                saveSite(admin).status shouldBe HttpStatusCode.OK
                val movie = addMemento(admin, isMonitored = true)
                get<AutomationInfo>(admin, "automation").mode shouldBe AutomationMode.SUGGEST

                sites.torrents = listOf(torrent(2, SECOND), torrent(3, OTHER))
                runTask(admin, "releases")
                awaitWanted(admin, movie, WantedState.SUGGESTED).suggestion?.releaseTitle shouldBe SECOND

                // What is missing already stays a suggestion.
                get<AutomationPreview>(admin, "automation/preview").missingCount shouldBe 1
                setMode(admin, AutomationMode.ON)
                sites.torrents = listOf(torrent(1, BEST)) + sites.torrents
                runTask(admin, "releases")
                findStatus(admin, movie).run {
                    state shouldBe WantedState.SUGGESTED
                    suggestsBecause shouldBe SuggestReason.EXISTING
                    suggestion?.releaseTitle shouldBe BEST
                }
                program.requests.shouldBeEmpty()

                setMode(admin, AutomationMode.OFF)
                setMode(admin, AutomationMode.ON, includesMissing = true)
                sites.torrents = listOf(torrent(4, "Memento.2000.1080p.BluRay.x264-NEWEST")) + sites.torrents
                runTask(admin, "releases")
                val key = program.awaitDownload(1)
                val download = awaitValue("the download") {
                    get<AcquisitionsResponse>(admin, "acquisitions").acquisitions.singleOrNull()
                }
                download.chosenBy shouldBe ChosenBy.SERVER
                val file = download.releaseTitle
                program.startLoading(key, "$file/$file.mkv")
                program.finishLoading(fs, key, "$file/$file.mkv")
                awaitDetails(admin, download.id, AcquisitionState.SEEDING)
                fs.findVideos() shouldHaveSize 1
                awaitWanted(admin, movie, WantedState.COMPLETE)

                val files = send(admin, HttpMethod.Post, "storage/files", json.encodeToString(StorageFilesBody(listOf(movie))))
                    .body<StorageFilesResponse>()
                    .files
                val removal = json.encodeToString(StorageRemovalBody(files, deleteFiles = true))
                send(admin, HttpMethod.Post, "storage/remove", removal).body<StorageRemovalResponse>().removedFiles shouldBe 1
                fs.findVideos().shouldBeEmpty()
                awaitWanted(admin, movie, WantedState.FILE_GONE)
                sites.torrents = listOf(torrent(5, "Memento.2000.1080p.BluRay.x264-LATER")) + sites.torrents
                runTask(admin, "releases")
                runTask(admin, "wanted")
                findStatus(admin, movie).state shouldBe WantedState.FILE_GONE
                program.requests shouldHaveSize 1
            }
        }

        test("movies of another program are only downloaded after switching over, and never those that were deleted") {
            val present = "/media/Movies/Memento (2000)/Memento (2000).mkv"
            val missing = "Varnholm.2000.1080p.BluRay.x264"
            val deleted = "Ostrava.2000.1080p.BluRay.x264"
            val radarr = FakeRadarr()
            radarr.answers["delayprofile"] = "[]"
            radarr.movies = listOf(
                FakeMovie(
                    77,
                    "Memento",
                    path = "/movies/Memento (2000)",
                    file = FakeFile(1, "/movies/Memento (2000)/Memento (2000).mkv", 0, 7),
                ),
                FakeMovie(78, "Varnholm", path = "/movies/Varnholm (2000)"),
                FakeMovie(79, "Ostrava", path = "/movies/Ostrava (2000)", file = FakeFile(3, "/movies/Ostrava (2000)/Ostrava.mkv", 5, 7)),
            )
            val sites = FakeSites()
            sites.torrents = listOf(torrent(1, "$missing-ONE"), torrent(2, "$deleted-ONE"), torrent(3, BEST))
            val programs = FakeDownloadClients()
            val requests = programs.qBittorrent.withSpace().requests
            integrationTest(
                "/media\n└── [Movies]/Memento (2000)/Memento (2000).mkv",
                downloadClients = programs,
                httpHandler = { request -> if (radarr.isFor(request)) radarr.answer(this, request) else sites.handler(this, request) },
                wireHandler = { request ->
                    val movie = radarr.movies.drop(1).find { "/movie/${it.tmdbId}" == request.url.encodedPath }
                    movie?.let {
                        respond(mementoAs(it.tmdbId, it.title), headers = headersOf(HttpHeaders.ContentType, "application/json"))
                    }
                },
                measure = { measured() },
                timeout = 120.seconds,
            ) {
                val admin = signupAdmin()
                waitForLibrary(MediaKind.MOVIE, admin)
                createClient(admin)
                graph.settingsDao.save(NO_KEPT_SPACE)
                saveSite(admin).status shouldBe HttpStatusCode.OK
                setMode(admin, AutomationMode.ON)
                val modifiedAt = fs.getPath(present).getLastModifiedTime()

                fun shouldBeUntouched() {
                    fs.findVideos().map { it.toString() } shouldBe listOf(present)
                    fs.getPath(present).getLastModifiedTime() shouldBe modifiedAt
                }

                suspend fun importMovies(): ImportSourceId {
                    val connect = json.encodeToString(ConnectProgramBody(ImportProgram.RADARR, RADARR, RADARR_KEY))
                    val connection = send(admin, HttpMethod.Post, "$IMPORTS/connect", connect).body<ProgramConnectionInfo>()
                    val folders = listOf(ImportFolder("/movies", "/media/Movies"))
                    val body = json.encodeToString(PreviewProgramBody(connection.connectionId, folders))
                    send(admin, HttpMethod.Post, "$IMPORTS/preview", body).status shouldBe HttpStatusCode.Accepted
                    val preview = awaitValue("the preview") {
                        get<ProgramPreview>(admin, "$IMPORTS/preview").takeIf { !it.isRunning }
                    }
                    preview.problem.shouldBeNull()
                    val import = json.encodeToString(ImportProgramBody(preview.id))
                    send(admin, HttpMethod.Post, "$IMPORTS/preview/import", import).status shouldBe HttpStatusCode.Accepted
                    val result = awaitValue("the import") {
                        get<ProgramSourcesResponse>(admin, IMPORTS).takeIf { it.run?.isRunning == false }
                    }
                    result.run?.problem.shouldBeNull()
                    return result.sources.single().id
                }

                val source = importMovies()
                val movies = get<WantedListResponse>(admin, "wanted").items.associate { it.title to it.metadataId }
                movies.keys shouldBe setOf("Memento", "Varnholm", "Ostrava")
                val (memento, varnholm, ostrava) = listOf("Memento", "Varnholm", "Ostrava").map(movies::getValue)
                awaitRefreshedTitles()
                // The releases of the tests can't be as large as whole movies.
                db.execute("UPDATE metadata SET runtime = ?", RUNTIME.toIsoString())

                suspend fun shouldHaveStates(
                    present: WantedState,
                    missing: WantedState,
                    deleted: WantedState,
                ) {
                    runTask(admin, "wanted")
                    withClue("Memento") { findStatus(admin, memento).state shouldBe present }
                    withClue("Varnholm") { findStatus(admin, varnholm).state shouldBe missing }
                    withClue("Ostrava") { findStatus(admin, ostrava).state shouldBe deleted }
                    shouldBeUntouched()
                }

                val managed = WantedState.MANAGED_ELSEWHERE
                shouldHaveStates(managed, managed, managed)
                runTask(admin, "releases")
                shouldHaveStates(managed, managed, managed)
                requests.shouldBeEmpty()

                val handover = "$IMPORTS/$source/handover"
                get<ProgramHandoverInfo>(admin, handover).run {
                    managedCount shouldBe 3
                    hasRecentImport.shouldBeTrue()
                    isAnswering.shouldBeTrue()
                }
                send(admin, HttpMethod.Post, handover, json.encodeToString(HandOverBody())).status shouldBe
                    HttpStatusCode.UnprocessableEntity
                val onlyNew = json.encodeToString(HandOverBody(isTurnedOff = true))
                send(admin, HttpMethod.Post, handover, onlyNew).status shouldBe HttpStatusCode.OK
                sites.torrents = listOf(torrent(4, "$missing-TWO"), torrent(5, "$deleted-TWO")) + sites.torrents
                runTask(admin, "releases")
                shouldHaveStates(WantedState.COMPLETE, WantedState.SUGGESTED, WantedState.FILE_GONE)
                findStatus(admin, varnholm).suggestsBecause shouldBe SuggestReason.EXISTING
                requests.shouldBeEmpty()

                send(admin, HttpMethod.Delete, handover).status shouldBe HttpStatusCode.OK
                shouldHaveStates(managed, managed, managed)
                importMovies() shouldBe source
                shouldHaveStates(managed, managed, managed)
                requests.shouldBeEmpty()

                radarr.isRunning = false
                send(admin, HttpMethod.Post, handover, json.encodeToString(HandOverBody(includesMissing = true))).status shouldBe
                    HttpStatusCode.OK
                sites.torrents = listOf(torrent(6, "$missing-THREE"), torrent(7, "$deleted-THREE")) + sites.torrents
                runTask(admin, "releases")
                programs.qBittorrent.awaitDownload(1)
                shouldHaveStates(WantedState.COMPLETE, WantedState.DOWNLOADING, WantedState.FILE_GONE)
                val download = get<AcquisitionsResponse>(admin, "acquisitions").acquisitions.single()
                download.metadataId shouldBe varnholm
                requests shouldHaveSize 1
                radarr.shouldOnlyBeRead()
            }
        }

        test("a season comes in one release, but without the episode that was deleted and the one that is there") {
            val release = "The.Pitt.S01.1080p.WEB-DL.x264-PACK"
            val present = "$PITT_FOLDER/The Pitt - S01E02 - 8.mkv"
            val sites = FakeSites()
            sites.torrents = listOf(showTorrent(1, release, size = 2_500_000_000))
            val programs = FakeDownloadClients()
            val program = programs.qBittorrent.withSpace()
            integrationTest(
                "/media\n└── [TV]/The Pitt (2025)/Season 1\n    ├── The Pitt - S01E01 - 7.mkv\n    └── The Pitt - S01E02 - 8.mkv",
                downloadClients = programs,
                httpHandler = sites.handler,
                wireHandler = pittHandler,
                measure = { measured() },
                timeout = 120.seconds,
            ) {
                val admin = signupAdmin()
                val show = awaitPitt(admin)
                val library = listLibraries(admin).single { it.mediaKind == MediaKind.TV }.id
                createClient(admin)
                graph.settingsDao.save(NO_KEPT_SPACE)
                saveSite(admin).status shouldBe HttpStatusCode.OK
                val names = LibraryImportSettings(
                    FileNamePatterns("{Series TitleYear}", "{Series Title} - S{season:00}E{episode:00}", seasonFolder = "Season {season}"),
                )
                send(admin, HttpMethod.Put, "library-imports/$library", json.encodeToString(names)).status shouldBe HttpStatusCode.OK
                val modifiedAt = fs.getPath(present).getLastModifiedTime()

                val body = UpdateMonitoringBody(listOf(show), isMonitored = true, rule = MonitoringRule.ALL, includesMissing = true)
                val preview = send(admin, HttpMethod.Post, "wanted/monitoring/preview", json.encodeToString(body)).body<MonitoringPreview>()
                preview.missingCount shouldBe 3
                val outdated = UpdateMonitoringBody(
                    metadataIds = listOf(show),
                    isMonitored = true,
                    rule = MonitoringRule.ALL,
                    includesMissing = true,
                    expected = MonitoringPreview(missingCount = 1),
                )
                send(admin, HttpMethod.Put, "wanted/monitoring", json.encodeToString(outdated)).status shouldBe HttpStatusCode.Conflict
                get<WantedTitleInfo>(admin, "wanted/$show").versions.shouldBeEmpty()
                send(admin, HttpMethod.Put, "wanted/monitoring", json.encodeToString(body)).status shouldBe HttpStatusCode.NoContent

                val deleted = findEpisodes(admin, show).getValue(1).id
                val files = send(admin, HttpMethod.Post, "storage/files", json.encodeToString(StorageFilesBody(listOf(show))))
                    .body<StorageFilesResponse>()
                    .files
                    .filter { "S01E01" in it.path }
                val removal = json.encodeToString(StorageRemovalBody(files, deleteFiles = true))
                send(admin, HttpMethod.Post, "storage/remove", removal).body<StorageRemovalResponse>().removedFiles shouldBe 1
                awaitValue("the deleted episode") {
                    findEpisodes(admin, show).getValue(1).takeIf { it.status.state == WantedState.FILE_GONE }
                }

                setMode(admin, AutomationMode.ON, includesMissing = true)
                runPlannedSearches()
                val key = program.awaitDownload(1)
                val download = get<AcquisitionsResponse>(admin, "acquisitions").acquisitions.single()
                download.chosenBy shouldBe ChosenBy.SERVER
                download.releaseTitle shouldBe release
                download.episodes.map { it.number } shouldBe listOf(3, 4, 5)

                val videos = (1..PITT_EPISODES).map { "$release/The.Pitt.S01E0$it.1080p.WEB-DL.x264-PACK.mkv" }
                program.files[key] = videos.mapIndexed { index, name -> ClientFile(index, name, 16L * MEGABYTE) }
                program.update(key, ClientDownloadState.WAITING_FOR_START) {
                    folder = "/downloads"
                    sizeBytes = 3 * 16L * MEGABYTE
                    leftBytes = sizeBytes
                    isPrivate = false
                }
                val skipped = awaitValue("the chosen files") {
                    graph.acquisitionTracker.wake()
                    program.skippedFiles[key]
                }
                skipped shouldBe setOf(0, 1)
                fs.getPath("/downloads/$release").createDirectories()
                videos.drop(2).forEach { fs.getPath("/downloads/$it").writeBytes(ByteArray(16 * MEGABYTE)) }
                program.update(key, ClientDownloadState.SEEDING) { leftBytes = 0 }
                awaitDetails(admin, download.id, AcquisitionState.SEEDING)

                fs.findEpisodeFiles() shouldBe listOf(present) + (3..5).map { "$PITT_FOLDER/The Pitt - S01E0$it.mkv" }
                fs.getPath(present).getLastModifiedTime() shouldBe modifiedAt
                awaitValue("the new files") {
                    findEpisodes(admin, show).takeIf { found -> (3..5).all { found.getValue(it).status.state == WantedState.COMPLETE } }
                }
                findEpisodes(admin, show).getValue(1).status.state shouldBe WantedState.FILE_GONE

                // Neither a new release nor a search for the season brings it back.
                sites.torrents = listOf(showTorrent(2, release.replace("PACK", "LATER"), size = 2_500_000_000)) +
                    showTorrent(3, "The.Pitt.S01E01.1080p.WEB-DL.x264-LATER")
                runTask(admin, "releases")
                val versionId = checkNotNull(get<WantedTitleInfo>(admin, "wanted/$show").versions.single().id)
                val season = get<TvShowResponse>(admin, "media/$show").seasons.single()
                season.episodeCount shouldBe PITT_EPISODES
                val search = json.encodeToString(SearchWantedBody(listOf(WantedKey(versionId, season.id))))
                send(admin, HttpMethod.Post, "wanted/search", search).run {
                    status shouldBe HttpStatusCode.Accepted
                    body<SearchNowResponse>().leftOut.map { it.item.metadataId to it.reason } shouldBe
                        listOf(deleted to RefusalReason.FILE_GONE)
                }
                runPlannedSearches()
                program.requests shouldHaveSize 1
                findEpisodes(admin, show).getValue(1).status.state shouldBe WantedState.FILE_GONE
            }
        }

        test("shows of another program are only downloaded after switching over, and never what was deleted") {
            val present = "$PITT_FOLDER/The Pitt - S01E01 - 7.mkv"
            val missing = "The.Pitt.S01E02.1080p.WEB-DL.x264"
            val deleted = "The.Pitt.S01E03.1080p.WEB-DL.x264"
            val off = "The.Pitt.S01E04.1080p.WEB-DL.x264"
            val sonarr = FakeSonarr()
            sonarr.answers["delayprofile"] = "[]"
            val sites = FakeSites()

            fun publish(
                number: Int,
                group: String,
            ) {
                val names = listOf(missing, deleted, off)
                sites.torrents = names.mapIndexed { index, name -> showTorrent(number * 10 + index, "$name-$group") } + sites.torrents
            }
            sites.torrents = emptyList()
            publish(1, "ONE")
            val programs = FakeDownloadClients()
            val requests = programs.qBittorrent.withSpace().requests
            integrationTest(
                "/media\n└── [TV]/The Pitt (2025)/Season 1/The Pitt - S01E01 - 7.mkv",
                downloadClients = programs,
                httpHandler = { request -> if (sonarr.isFor(request)) sonarr.answer(this, request) else sites.handler(this, request) },
                wireHandler = pittHandler,
                measure = { measured() },
                timeout = 120.seconds,
            ) {
                val admin = signupAdmin()
                val show = awaitPitt(admin)
                createClient(admin)
                graph.settingsDao.save(NO_KEPT_SPACE)
                saveSite(admin).status shouldBe HttpStatusCode.OK
                setMode(admin, AutomationMode.ON)
                sonarr.shows = listOf(pittOfSonarr(fs.getPath(present).fileSize()))
                val modifiedAt = fs.getPath(present).getLastModifiedTime()

                suspend fun importShows(): ImportSourceId {
                    val connect = json.encodeToString(ConnectProgramBody(ImportProgram.SONARR, SONARR, SONARR_KEY))
                    val connection = send(admin, HttpMethod.Post, "$IMPORTS/connect", connect).body<ProgramConnectionInfo>()
                    val body = json.encodeToString(PreviewProgramBody(connection.connectionId, listOf(ImportFolder("/tv", "/media/TV"))))
                    send(admin, HttpMethod.Post, "$IMPORTS/preview", body).status shouldBe HttpStatusCode.Accepted
                    val preview = awaitValue("the preview") {
                        get<ProgramPreview>(admin, "$IMPORTS/preview").takeIf { !it.isRunning }
                    }
                    preview.problem.shouldBeNull()
                    val import = json.encodeToString(ImportProgramBody(preview.id))
                    send(admin, HttpMethod.Post, "$IMPORTS/preview/import", import).status shouldBe HttpStatusCode.Accepted
                    val result = awaitValue("the import") {
                        get<ProgramSourcesResponse>(admin, IMPORTS).takeIf { it.run?.isRunning == false }
                    }
                    result.run?.problem.shouldBeNull()
                    return result.sources.single().id
                }

                suspend fun shouldHaveStates(vararg expected: WantedState) {
                    runTask(admin, "wanted")
                    runTask(admin, "releases")
                    runPlannedSearches()
                    findEpisodes(admin, show).values.map { it.status.state } shouldBe expected.toList()
                    fs.findEpisodeFiles() shouldBe listOf(present)
                    fs.getPath(present).getLastModifiedTime() shouldBe modifiedAt
                }

                val managed = WantedState.MANAGED_ELSEWHERE
                val notMonitored = WantedState.NOT_MONITORED
                val source = importShows()
                shouldHaveStates(managed, managed, managed, notMonitored, notMonitored)
                requests.shouldBeEmpty()
                sites.urls.filter { "q=" in it }.shouldBeEmpty()

                val handover = "$IMPORTS/$source/handover"
                val onlyNew = json.encodeToString(HandOverBody(isTurnedOff = true))
                send(admin, HttpMethod.Post, handover, onlyNew).status shouldBe HttpStatusCode.OK
                publish(2, "TWO")
                shouldHaveStates(WantedState.UPGRADE_POSSIBLE, WantedState.SUGGESTED, WantedState.FILE_GONE, notMonitored, notMonitored)
                findEpisodes(admin, show).getValue(2).status.suggestsBecause shouldBe SuggestReason.EXISTING
                requests.shouldBeEmpty()

                send(admin, HttpMethod.Delete, handover).status shouldBe HttpStatusCode.OK
                shouldHaveStates(managed, managed, managed, notMonitored, notMonitored)
                importShows() shouldBe source
                shouldHaveStates(managed, managed, managed, notMonitored, notMonitored)
                requests.shouldBeEmpty()

                sonarr.isRunning = false
                send(admin, HttpMethod.Post, handover, json.encodeToString(HandOverBody(includesMissing = true))).status shouldBe
                    HttpStatusCode.OK
                publish(3, "THREE")
                shouldHaveStates(WantedState.UPGRADE_POSSIBLE, WantedState.DOWNLOADING, WantedState.FILE_GONE, notMonitored, notMonitored)
                val download = get<AcquisitionsResponse>(admin, "acquisitions").acquisitions.single()
                download.episodes.map { it.number } shouldBe listOf(2)
                requests shouldHaveSize 1
                sonarr.shouldOnlyBeRead()
            }
        }

        test("a result can be downloaded without a title, and is never imported") {
            val sites = FakeSites()
            val programs = FakeDownloadClients()
            val program = programs.qBittorrent
            integrationTest(LIBRARIES, downloadClients = programs, httpHandler = sites.handler, measure = { measured() }) {
                val admin = signupAdmin()
                createClient(admin)
                saveSite(admin).status shouldBe HttpStatusCode.OK
                val found = search(admin, SearchReleasesBody(text = "hidden movie", category = SearchCategory.MOVIES))
                sites.urls.single() shouldContain "hidden"
                found.target.shouldBeNull()
                found.releases shouldHaveSize 3
                found.find(OTHER).isAccepted.shouldBeTrue()

                val response = download(admin, found, DownloadReleaseBody(found.find(OTHER).id))
                response.status shouldBe HttpStatusCode.OK
                val id = response.body<AcquisitionInfo>().id
                val key = program.awaitDownload(1)
                program.startLoading(key, "$OTHER/$OTHER.mkv")
                program.finishLoading(fs, key, "$OTHER/$OTHER.mkv")
                val details = awaitDetails(admin, id, AcquisitionState.SEEDING).acquisition
                details.metadataId.shouldBeNull()
                details.importedAt.shouldBeNull()
                details.startedBy shouldBe AcquisitionStart.UNLINKED
                fs.findVideos().shouldBeEmpty()
                fs.getPath("/downloads/$OTHER/$OTHER.mkv").exists().shouldBeTrue()
                program.changes.none { it.startsWith("remove") }.shouldBeTrue()
            }
        }

        test("an NZB file is loaded with the key, which nobody sees") {
            val sites = FakeSites()
            val programs = FakeDownloadClients()
            val logs = recordLogs {
                integrationTest(LIBRARIES, downloadClients = programs, httpHandler = sites.handler, measure = { measured() }) {
                    val admin = signupAdmin()
                    createClient(admin, DownloadClientType.SABNZBD)
                    val movie = addMemento(admin)
                    saveSite(admin, NZBGEEK).run {
                        status shouldBe HttpStatusCode.UnprocessableEntity
                        bodyAsText() shouldContain "key"
                    }
                    val saved = saveSite(admin, NZBGEEK, key = KEY)
                    saved.status shouldBe HttpStatusCode.OK
                    saved.body<ReleaseProviderInfo>().hasKey.shouldBeTrue()

                    val found = search(admin, SearchReleasesBody(AcquisitionTarget(movie)))
                    val release = found.releases.single()
                    withClue(release.refusals) { release.isAccepted.shouldBeTrue() }
                    release.locations
                        .single()
                        .detailsUrl
                        .shouldBeNull()
                    val response = download(admin, found, DownloadReleaseBody(release.id))
                    response.status shouldBe HttpStatusCode.OK
                    programs.sabnzbd.awaitDownload(1)
                    programs.sabnzbd.requests
                        .single()
                        .source.nzbFile
                        .shouldNotBeNull()
                    sites.urls.last() shouldContain "https://nzb.test/api"
                    val id = response.body<AcquisitionInfo>().id
                    listOf(
                        "acquisitions",
                        "acquisitions/$id",
                        "acquisitions/history",
                        "releases/providers",
                        "release-providers",
                        "settings",
                    ).forEach { send(admin, HttpMethod.Get, it).status shouldBe HttpStatusCode.OK }
                }
            }
            logs.find(KEY).shouldBeEmpty()
        }

        test("the settings of sites are only for administrators at a device") {
            val sites = FakeSites()
            integrationTest(httpHandler = sites.handler) {
                val admin = signupAdmin()
                val downloader = signup("downloader", createInvite(admin, ContentAccess.All, Permission.ManageTorrents))
                val key = send(admin, HttpMethod.Post, "api-keys", json.encodeToString(CreateApiKeyBody("Script")))
                    .body<CreateApiKeyResponse>()
                    .key
                val body = createOldBody()
                val new = json.encodeToString(NewReleaseProviderBody("piratebay", ReleaseProviderSettings(isEnabled = true)))
                listOf(
                    Triple(HttpMethod.Get, "release-providers", null),
                    Triple(HttpMethod.Get, "release-providers/catalog", null),
                    Triple(HttpMethod.Post, "release-providers", new),
                    Triple(HttpMethod.Post, "release-providers/check", new),
                    Triple(HttpMethod.Delete, "release-providers/piratebay", null),
                    Triple(HttpMethod.Put, "release-providers/piratebay", body),
                    Triple(HttpMethod.Post, "release-providers/piratebay/check", body),
                ).forEach { (method, path, content) ->
                    withClue("${method.value} $path") {
                        send(downloader, method, path, content).status shouldBe HttpStatusCode.Forbidden
                        val request = client.request("/api/$path") {
                            this.method = method
                            header(API_KEY_HEADER, key)
                            contentType(ContentType.Application.Json)
                            setBody(content ?: "")
                        }
                        request.status shouldBe HttpStatusCode.Forbidden
                        client.request("/api/$path") { this.method = method }.status shouldBe HttpStatusCode.Unauthorized
                    }
                }
                get<ReleaseProvidersResponse>(admin, "release-providers").providers.shouldBeEmpty()
                get<SearchableProvidersResponse>(downloader, "releases/providers").providers.shouldBeEmpty()
                saveSite(admin, ReleaseProviderId("unknown")).status shouldBe HttpStatusCode.NotFound
                send(admin, HttpMethod.Post, "release-providers/unknown/check", body).status shouldBe HttpStatusCode.NotFound
                send(admin, HttpMethod.Put, "release-providers/piratebay", "{").status shouldBe HttpStatusCode.UnprocessableEntity
                saveSite(admin, settings = ReleaseProviderSettings(address = "ftp://site.test")).status shouldBe
                    HttpStatusCode.UnprocessableEntity
                sites.urls.shouldBeEmpty()

                saveSite(admin).status shouldBe HttpStatusCode.OK
                get<SearchableProvidersResponse>(downloader, "releases/providers").providers.single().id shouldBe PIRATE_BAY
            }
        }

        test("a test tells what is wrong with a site, also in the health of the server") {
            val sites = FakeSites()
            integrationTest(httpHandler = sites.handler) {
                val admin = signupAdmin()

                suspend fun check(key: String): ReleaseProviderCheck {
                    val body = createOldBody(key = key)
                    return send(admin, HttpMethod.Post, "release-providers/nzbgeek/check", body).body()
                }

                suspend fun findHealth() = get<List<HealthCheck>>(admin, "admin/health").filter { it.name == "Release search" }
                check("wrong key").run {
                    isWorking.shouldBeFalse()
                    problem shouldBe ProviderProblem.LOGIN_REFUSED
                }
                check(KEY).isWorking.shouldBeTrue()
                // Nothing of it was saved.
                get<ReleaseProvidersResponse>(admin, "release-providers").providers.none { it.hasKey }.shouldBeTrue()

                saveSite(admin, NZBGEEK, key = "wrong key").status shouldBe HttpStatusCode.OK
                findHealth().shouldBeEmpty()
                val count = sites.urls.size
                val found = search(admin, SearchReleasesBody(text = "memento", category = SearchCategory.MOVIES))
                found.providers.single().problem shouldBe ProviderProblem.LOGIN_REFUSED
                findHealth().single().status shouldBe HealthStatus.WARNING
                // It isn't tried again with the same key.
                search(admin, SearchReleasesBody(text = "memento", category = SearchCategory.MOVIES))
                    .providers
                    .single()
                    .state shouldBe SearchedProviderState.SKIPPED
                sites.urls.size shouldBe count + 1
            }
        }

        test("limited users only search titles that they can see, and don't see the names of others") {
            val sites = FakeSites()
            val programs = FakeDownloadClients()
            integrationTest(downloadClients = programs, httpHandler = sites.handler) {
                val admin = signupAdmin()
                createClient(admin)
                saveSite(admin).status shouldBe HttpStatusCode.OK
                val titles = TestLibrary(db)
                val visible = titles.addMovie("visible", minAge = 12)
                titles.addMovie("hidden-by-age", minAge = 18)
                val library = titles.libraryId(MediaKind.MOVIE)
                val hiddenDirectory = titles.addDirectory(MediaKind.MOVIE)
                val inOther = titles.addMovie("hidden-by-library", hasFile = false, minAge = 6)
                titles.addFile(inOther, directory = hiddenDirectory)
                db.execute(
                    "UPDATE metadata SET title = 'Memento', first_available_at = '2000-09-05T00:00:00Z', runtime = 'PT10M' WHERE id = 'visible'",
                )

                val access = ContentAccess(setOf(library), maxAge = 12)
                val limited = signup("limited", createInvite(admin, access, Permission.ManageTorrents))
                val unlimited = signup("unlimited", createInvite(admin, ContentAccess.All, Permission.ManageTorrents))
                val viewer = signupInvited(admin, "viewer", ContentAccess.All)
                val target = AcquisitionTarget(visible, libraryId = library)

                listOf("hidden-by-age", "hidden-by-library", "unknown").forEach { id ->
                    startSearch(limited, SearchReleasesBody(AcquisitionTarget(MetadataId(id))))
                        .shouldFailWith(HttpStatusCode.NotFound, AcquisitionProblem.TITLE_NOT_FOUND)
                }
                listOf(SearchReleasesBody(text = "hidden"), SearchReleasesBody(target, text = "hidden")).forEach { body ->
                    startSearch(limited, body).shouldFailWith(HttpStatusCode.Forbidden, AcquisitionProblem.LIBRARY_NOT_ALLOWED)
                }
                startSearch(limited, SearchReleasesBody(AcquisitionTarget(visible, libraryId = hiddenDirectory.libraryId)))
                    .shouldFailWith(HttpStatusCode.Forbidden, AcquisitionProblem.LIBRARY_NOT_ALLOWED)
                sites.urls.shouldBeEmpty()

                val all = search(unlimited, SearchReleasesBody(target))
                val own = search(limited, SearchReleasesBody(target))
                withClue(all.releases) { own.releases.map { it.title }.toSet() shouldBe setOf(BEST, SECOND) }
                all.releases shouldHaveSize 3
                // The ids of torrents are the same in every search.
                download(limited, own, DownloadReleaseBody(all.find(OTHER).id, ignoresRefusals = true))
                    .shouldFailWith(HttpStatusCode.NotFound, AcquisitionProblem.SEARCH_NOT_FOUND)
                val forHidden = DownloadReleaseBody(own.find(BEST).id, AcquisitionTarget(MetadataId("hidden-by-age")))
                download(limited, own, forHidden).shouldFailWith(HttpStatusCode.NotFound, AcquisitionProblem.TITLE_NOT_FOUND)

                // Searches belong to one user.
                val path = "releases/searches/${all.id}"
                listOf(admin, limited).forEach { other ->
                    send(other, HttpMethod.Get, path).shouldFailWith(HttpStatusCode.NotFound, AcquisitionProblem.SEARCH_NOT_FOUND)
                    send(other, HttpMethod.Delete, path).status shouldBe HttpStatusCode.NotFound
                    download(other, all, DownloadReleaseBody(all.find(BEST).id)).status shouldBe HttpStatusCode.NotFound
                }
                listOf("releases/providers", "quality-profiles", path).forEach {
                    withClue(it) { send(viewer, HttpMethod.Get, it).status shouldBe HttpStatusCode.Forbidden }
                }
                startSearch(viewer, SearchReleasesBody(target)).status shouldBe HttpStatusCode.Forbidden
                download(viewer, all, DownloadReleaseBody(all.find(BEST).id)).status shouldBe HttpStatusCode.Forbidden
                AcquisitionDao(db).findEntries(ContentAccess.All, AcquisitionState.entries.toSet()).shouldBeEmpty()
                programs.qBittorrent.requests.shouldBeEmpty()

                send(unlimited, HttpMethod.Delete, path).status shouldBe HttpStatusCode.NoContent
                send(unlimited, HttpMethod.Get, path).status shouldBe HttpStatusCode.NotFound
            }
        }

        test("a read-only key sees sites, but searches and downloads nothing") {
            integrationTest {
                val admin = signupAdmin()
                val key = send(admin, HttpMethod.Post, "api-keys", json.encodeToString(CreateApiKeyBody("Dashboard", isReadOnly = true)))
                    .body<CreateApiKeyResponse>()
                    .key

                suspend fun ask(
                    method: HttpMethod,
                    path: String,
                ) = client
                    .request("/api/$path") {
                        this.method = method
                        header(API_KEY_HEADER, key)
                        contentType(ContentType.Application.Json)
                        if (method != HttpMethod.Get) setBody("{}")
                    }.status
                ask(HttpMethod.Get, "releases/providers") shouldBe HttpStatusCode.OK
                ask(HttpMethod.Get, "quality-profiles") shouldBe HttpStatusCode.OK
                ask(HttpMethod.Post, "releases/searches") shouldBe HttpStatusCode.Forbidden
                ask(HttpMethod.Post, "releases/searches/id/download") shouldBe HttpStatusCode.Forbidden
                ask(HttpMethod.Delete, "releases/searches/id") shouldBe HttpStatusCode.Forbidden
            }
        }

        test("the quality for new titles is chosen by administrators, and always one") {
            integrationTest {
                val admin = signupAdmin()
                val manager = signup("manager", createInvite(admin, ContentAccess.All, Permission.ManageTorrents))

                suspend fun find() = get<QualityProfilesResponse>(manager, "quality-profiles").profiles
                val other = find().first { !it.isDefault }
                find().forEach { profile -> withClue(profile.name) { profile.qualities.flatten().shouldNotBeEmpty() } }
                send(manager, HttpMethod.Put, "quality-profiles/${other.id}/default").status shouldBe HttpStatusCode.Forbidden
                send(admin, HttpMethod.Put, "quality-profiles/unknown/default").status shouldBe HttpStatusCode.NotFound
                send(admin, HttpMethod.Put, "quality-profiles/${other.id}/default").status shouldBe HttpStatusCode.NoContent
                find().filter { it.isDefault }.map { it.id } shouldBe listOf(other.id)
                find().first { it.id == other.id }.qualities shouldBe other.qualities
            }
        }

        test("results tell which languages their names have") {
            val sites = FakeSites()
            val german = "Memento.2000.German.DL.1080p.BluRay.x264-GROUP"
            sites.torrents = listOf(torrent(1, BEST), torrent(2, german))
            integrationTest(LIBRARIES, httpHandler = sites.handler) {
                val admin = signupAdmin()
                saveSite(admin).status shouldBe HttpStatusCode.OK
                val found = search(admin, SearchReleasesBody(text = "memento"))
                found.find(BEST).languages.shouldBeEmpty()
                found.find(german).languages shouldBe listOf("deu", FoundRelease.MANY_LANGUAGES)
            }
        }

        test("results with a policy tell what they have, who made them and how good they are") {
            val sites = FakeSites()
            integrationTest(LIBRARIES, httpHandler = sites.handler) {
                val admin = signupAdmin()
                val movie = addMemento(admin)
                saveSite(admin).status shouldBe HttpStatusCode.OK
                search(admin, SearchReleasesBody(AcquisitionTarget(movie))).run {
                    policyName.shouldBeNull()
                    find(BEST).run {
                        score.shouldBeNull()
                        group shouldBe "BEST"
                        labels shouldContain "H.264"
                    }
                }

                val profile = get<QualityProfilesResponse>(admin, "quality-profiles").profiles.first { it.isDefault }
                val picture = PolicyItem("picture", 10, listOf(PolicyChoice("1080p"), PolicyChoice("720p")))
                val codec = PolicyItem("codec", 5, listOf(PolicyChoice("hevc"), PolicyChoice("h264")))
                val body = SavePolicyBody("Movies", ReleasePolicy(listOf(picture, codec)))
                send(admin, HttpMethod.Put, "policies/${profile.id}", json.encodeToString(body)).status shouldBe HttpStatusCode.NoContent
                search(admin, SearchReleasesBody(AcquisitionTarget(movie))).run {
                    policyName shouldBe "Movies"
                    listOf(BEST to "BEST", SECOND to "SECOND").forEach { (title, group) ->
                        find(title).run {
                            this.group shouldBe group
                            labels.first() shouldContain "1080p"
                            labels shouldContain "H.264"
                            score.shouldNotBeNull().parts.map { it.type } shouldBe listOf("picture", "codec")
                        }
                    }
                }
            }
        }

        test("what isn't valid or possible is told") {
            val sites = FakeSites()
            integrationTest(LIBRARIES, downloadClients = FakeDownloadClients(), httpHandler = sites.handler, timeout = 90.seconds) {
                val admin = signupAdmin()
                val movie = addMemento(admin)
                saveSite(admin).status shouldBe HttpStatusCode.OK
                val target = AcquisitionTarget(movie)
                listOf("{}", "{", """{"text":"  "}""", """{"text":"${"a".repeat(RELEASE_SEARCH_LENGTH_MAX + 1)}"}""").forEach { body ->
                    withClue(body.take(20)) {
                        send(admin, HttpMethod.Post, "releases/searches", body).status shouldBe HttpStatusCode.UnprocessableEntity
                    }
                }
                send(admin, HttpMethod.Get, "releases/searches/unknown")
                    .shouldFailWith(HttpStatusCode.NotFound, AcquisitionProblem.SEARCH_NOT_FOUND)
                get<QualityProfilesResponse>(admin, "quality-profiles").profiles.run {
                    size shouldBe 4
                    count { it.isDefault } shouldBe 1
                }

                // Nothing can load it yet.
                val found = search(admin, SearchReleasesBody(target))
                found.find(BEST).run {
                    canDownload.shouldBeFalse()
                    refusals.map { it.reason } shouldBe listOf(RefusalReason.NO_CLIENT)
                }
                createClient(admin)
                download(admin, found, DownloadReleaseBody("unknown"))
                    .shouldFailWith(HttpStatusCode.NotFound, AcquisitionProblem.SEARCH_NOT_FOUND)
                download(admin, found, DownloadReleaseBody(found.find(OTHER).id))
                    .shouldFailWith(HttpStatusCode.Conflict, AcquisitionProblem.RELEASE_REFUSED)
                send(admin, HttpMethod.Post, "releases/searches/${found.id}/download", "{}").status shouldBe
                    HttpStatusCode.UnprocessableEntity
                saveSite(admin, settings = ReleaseProviderSettings(isEnabled = false)).status shouldBe HttpStatusCode.OK
                download(admin, found, DownloadReleaseBody(found.find(BEST).id)).run {
                    status shouldBe HttpStatusCode.BadGateway
                    val error = body<AcquisitionError>()
                    error.problem shouldBe AcquisitionProblem.RELEASE_NOT_LOADED
                    error.providerProblem shouldBe ProviderProblem.NOT_FOUND
                }

                saveSite(admin).status shouldBe HttpStatusCode.OK
                sites.isDown = true
                search(admin, SearchReleasesBody(target)).run {
                    releases.shouldBeEmpty()
                    providers.single().state shouldBe SearchedProviderState.FAILED
                    providers.single().problem shouldBe ProviderProblem.BLOCKED
                }
                (get<MediaLookupResponse>(admin, "media/$movie") as MovieResponse).mediaLinks.shouldBeEmpty()
            }
        }
    })
