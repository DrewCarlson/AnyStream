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
import anystream.db.AcquisitionDao
import anystream.db.RecycledFileDao
import anystream.db.ReleaseSearchDao
import anystream.db.StoredReleaseDao
import anystream.db.TestLibrary
import anystream.db.WantedItemDao
import anystream.db.WantedTitleDao
import anystream.db.createAcquisition
import anystream.db.createRecycledFile
import anystream.db.createReleaseSearch
import anystream.db.createReleaseSearchResult
import anystream.db.createWantedItem
import anystream.db.createWantedTitle
import anystream.db.createWantedVersion
import anystream.db.key
import anystream.db.tables.references.METADATA
import anystream.json
import anystream.library.files.MeasuredFile
import anystream.models.AcquisitionEventKind
import anystream.models.AcquisitionId
import anystream.models.AcquisitionState
import anystream.models.ContentAccess
import anystream.models.DownloadClientType
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.MonitoringRule
import anystream.models.Permission
import anystream.models.ReleaseSearchId
import anystream.models.StoredSearchPurpose
import anystream.models.StreamEncoding
import anystream.models.StreamEncodingId
import anystream.models.StreamEncodingType
import anystream.models.api.API_KEY_HEADER
import anystream.models.api.AcquisitionAction
import anystream.models.api.AcquisitionDetails
import anystream.models.api.AcquisitionError
import anystream.models.api.AcquisitionInfo
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AcquisitionTarget
import anystream.models.api.AcquisitionsResponse
import anystream.models.api.AddAcquisitionBody
import anystream.models.api.AddWantedBody
import anystream.models.api.AssignFilesBody
import anystream.models.api.ChooseFileBody
import anystream.models.api.CreateApiKeyBody
import anystream.models.api.CreateApiKeyResponse
import anystream.models.api.DownloadClientBody
import anystream.models.api.DownloadClientSettings
import anystream.models.api.FileNamePatterns
import anystream.models.api.FilesInTheWay
import anystream.models.api.ImportDownloadBody
import anystream.models.api.LibraryImportSettings
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MonitoringPreview
import anystream.models.api.MovieResponse
import anystream.models.api.MoviesResponse
import anystream.models.api.PresentFilesBody
import anystream.models.api.PresentFilesResponse
import anystream.models.api.RecycledFilesResponse
import anystream.models.api.SearchWantedBody
import anystream.models.api.UpdateEpisodesBody
import anystream.models.api.UpdateMonitoringBody
import anystream.models.api.UpdateNamesakeBody
import anystream.models.api.UpdateWantedBody
import anystream.models.api.WantedEpisodesResponse
import anystream.models.api.WantedKey
import anystream.models.api.WantedLookupResponse
import anystream.models.api.WantedTitleInfo
import anystream.models.api.WantedVersion
import anystream.service.acquisition.FakeDownloadClients
import anystream.service.acquisition.FakeDownloadProgram
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldMatch
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import io.ktor.client.call.body
import io.ktor.client.engine.mock.respondError
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import java.nio.file.FileSystem
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.encoding.Base64
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.fileSize
import kotlin.io.path.walk
import kotlin.io.path.writeBytes
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val LIBRARIES = """
/media
├── [Movies]
└── [TV]
"""
private const val PASSKEY = "0123secretpasskey"
private const val HASH = "0123456789abcdef0123456789abcdef01234567"
private const val RELEASE = "Memento.2000.1080p.BluRay.x264-GROUP"
private const val LINK = "magnet:?xt=urn:btih:$HASH&dn=$RELEASE&tr=http://tracker.test/$PASSKEY/announce"
private const val MEMENTO = "wire:movie:77"
private const val MEGABYTE = 1024 * 1024
private val RUNTIME = 10.minutes
private val SECRETS = listOf(PASSKEY, "btih", "tracker.test", "right password", "right key")
private val NAMES = LibraryImportSettings(FileNamePatterns("{Movie Title} ({Release Year})", "{Movie Title} ({Release Year})"))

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
): T {
    val response = send(session, HttpMethod.Get, path)
    withClue(path) { response.status shouldBe HttpStatusCode.OK }
    val text = response.bodyAsText()
    SECRETS.forEach { text shouldNotContain it }
    return json.decodeFromString(text)
}

private suspend fun HttpResponse.shouldFailWith(
    expected: HttpStatusCode,
    problem: AcquisitionProblem,
) {
    status shouldBe expected
    body<AcquisitionError>().problem shouldBe problem
}

private suspend fun IntegrationTestScope.findLibrary(
    session: String,
    kind: MediaKind,
): LibraryId = listLibraries(session).single { it.mediaKind == kind }.id

private suspend fun IntegrationTestScope.createClient(
    session: String,
    type: DownloadClientType,
) {
    val isTorrentClient = type == DownloadClientType.QBITTORRENT
    val settings = DownloadClientSettings(
        type = type,
        name = type.name,
        url = "http://client.test:8080",
        username = "admin",
        ratioGoal = if (isTorrentClient) 1.0 else null,
    )
    val body = DownloadClientBody(settings, secret = if (isTorrentClient) "right password" else "right key")
    send(session, HttpMethod.Post, "download-clients", json.encodeToString(body)).status shouldBe HttpStatusCode.OK
}

/** Adds the movie, which the server doesn't know yet, with everything that an import needs. */
private suspend fun IntegrationTestScope.addMemento(
    session: String,
    isNamed: Boolean = true,
): MetadataId {
    val library = findLibrary(session, MediaKind.MOVIE)
    val body = AddWantedBody(MEMENTO, WantedVersion(libraryId = library))
    val response = send(session, HttpMethod.Post, "wanted", json.encodeToString(body))
    response.status shouldBe HttpStatusCode.OK
    val id = response.body<WantedTitleInfo>().metadataId
    awaitRefreshedTitles()
    // The files of the tests can't be as large as those of a whole movie.
    db.execute("UPDATE metadata SET runtime = ? WHERE id = ?", RUNTIME.toIsoString(), id.value)
    if (isNamed) saveNames(session, library)
    return id
}

private suspend fun IntegrationTestScope.saveNames(
    session: String,
    library: LibraryId,
) {
    send(session, HttpMethod.Put, "library-imports/$library", json.encodeToString(NAMES)).status shouldBe HttpStatusCode.OK
}

private suspend fun IntegrationTestScope.addDownload(
    session: String,
    body: AddAcquisitionBody,
): AcquisitionId {
    val response = send(session, HttpMethod.Post, "acquisitions", json.encodeToString(body))
    response.status shouldBe HttpStatusCode.OK
    val text = response.bodyAsText()
    SECRETS.forEach { text shouldNotContain it }
    return json.decodeFromString<AcquisitionInfo>(text).id
}

/** Asks the clients all the time, instead of every few seconds. */
private suspend fun IntegrationTestScope.awaitState(
    session: String,
    id: AcquisitionId,
    state: AcquisitionState,
): AcquisitionDetails =
    awaitValue("the state $state") {
        graph.acquisitionTracker.wake()
        val details = get<AcquisitionDetails>(session, "acquisitions/$id")
        val present = details.acquisition
        check(present.state != AcquisitionState.FAILED) { "It failed: ${present.reason} ${present.reasonDetail}" }
        details.takeIf { present.state == state }
    }

private suspend fun FakeDownloadProgram.awaitDownload(count: Int = 1): String {
    awaitValue("the download in the client") { requests.takeIf { it.size >= count } }
    return "added-$count"
}

private fun FakeDownloadProgram.startLoading(
    id: String,
    release: String = RELEASE,
    megabytes: Int = 16,
) {
    files[id] = listOf(ClientFile(0, "$release/$release.mkv", megabytes.toLong() * MEGABYTE))
    update(id, ClientDownloadState.DOWNLOADING) {
        folder = "/downloads"
        sizeBytes = megabytes.toLong() * MEGABYTE
        leftBytes = sizeBytes / 2
        isPrivate = false
    }
}

private fun FakeDownloadProgram.finishLoading(
    fs: FileSystem,
    id: String,
    release: String = RELEASE,
    megabytes: Int = 16,
) {
    val folder = fs.getPath("/downloads/$release").createDirectories()
    folder.resolve("$release.mkv").writeBytes(ByteArray(megabytes * MEGABYTE))
    update(id, ClientDownloadState.SEEDING) { leftBytes = 0 }
}

private fun FileSystem.findVideos(): List<Path> = getPath("/media/Movies").walk().filter { it.extension == "mkv" }.toList()

private suspend fun IntegrationTestScope.findPage(
    session: String,
    id: MetadataId,
): MovieResponse = get<MediaLookupResponse>(session, "media/$id") as MovieResponse

private suspend fun IntegrationTestScope.findFiles(
    session: String,
    id: MetadataId,
): List<MediaLink> = findPage(session, id).mediaLinks

class AcquisitionIntegrationTest :
    FunSpec({
        test("a link for a new movie ends as a file of the library") {
            val programs = FakeDownloadClients()
            val program = programs.qBittorrent
            integrationTest(LIBRARIES, downloadClients = programs, measure = { measured() }) {
                val admin = signupAdmin()
                createClient(admin, DownloadClientType.QBITTORRENT)
                val results = get<WantedLookupResponse>(admin, "wanted/lookup?query=Memento&kind=MOVIE").results
                val found = results.first { it.remoteId == MEMENTO }
                found.metadataId.shouldBeNull()
                // The server doesn't have its pictures yet.
                val extras = (get<MediaLookupResponse>(admin, "wanted/lookup/$MEMENTO") as MovieResponse).extras
                extras.posterUrl.orEmpty() shouldStartWith "https://"
                val movie = addMemento(admin)
                val library = findLibrary(admin, MediaKind.MOVIE)
                // Only what has files is in the library.
                get<MoviesResponse>(admin, "library/$library").movies.shouldBeEmpty()

                val id = addDownload(admin, AddAcquisitionBody(AcquisitionTarget(movie), link = LINK, seeds = true))
                AcquisitionDao(db).find(id)?.seeds shouldBe true
                send(admin, HttpMethod.Post, "acquisitions", json.encodeToString(AddAcquisitionBody(AcquisitionTarget(movie), link = LINK)))
                    .shouldFailWith(HttpStatusCode.Conflict, AcquisitionProblem.ALREADY_DOWNLOADING)
                val key = program.awaitDownload()
                program.requests
                    .single()
                    .source.magnetLink shouldBe LINK
                program.startLoading(key)
                awaitState(admin, id, AcquisitionState.DOWNLOADING).files.map { it.index } shouldBe listOf(0)
                val page = awaitValue("the progress on the page") {
                    findPage(admin, movie).acquisition
                }
                page.state shouldBe AcquisitionState.DOWNLOADING
                page.acquisitionId shouldBe id
                fs.findVideos().shouldBeEmpty()

                program.finishLoading(fs, key)
                awaitState(admin, id, AcquisitionState.SEEDING).acquisition.importedAt.shouldNotBeNull()
                val file = fs.findVideos().single()
                "$file" shouldMatch Regex("""/media/Movies/Memento \((\d{4})\)/Memento \(\1\)\.mkv""")
                file.fileSize() shouldBe 16L * MEGABYTE
                findFiles(admin, movie).single().filePath shouldBe "$file"
                findPage(admin, movie).acquisition.shouldBeNull()
                // The client still needs its files.
                fs.getPath("/downloads/$RELEASE/$RELEASE.mkv").exists().shouldBeTrue()
                program.changes.none { it.startsWith("remove") }.shouldBeTrue()

                program.update(key, ClientDownloadState.SEEDING) { ratio = 1.5 }
                awaitState(admin, id, AcquisitionState.FINISHED)
                awaitValue("the removal from the client") {
                    graph.acquisitionTracker.wake()
                    program.changes.find { it == "remove $key with files" }
                }
                file.exists().shouldBeTrue()
                get<AcquisitionsResponse>(admin, "acquisitions").acquisitions.shouldBeEmpty()

                // A title that nobody wants anymore isn't an error, only one that doesn't exist.
                send(admin, HttpMethod.Delete, "wanted/$movie").status shouldBe HttpStatusCode.NoContent
                get<WantedTitleInfo>(admin, "wanted/$movie").versions.shouldBeEmpty()
                send(admin, HttpMethod.Get, "wanted/missing").status shouldBe HttpStatusCode.NotFound
                db.execute("UPDATE metadata SET first_available_at = ? WHERE id = ?", "1999-09-05T00:00:00Z", movie.value)
                get<WantedLookupResponse>(admin, "wanted/lookup?query=Memento&kind=MOVIE")
                    .results
                    .first { it.metadataId == movie }
                    .year shouldBe 1999
                AcquisitionDao(db).findSource(id).shouldBeNull()
                listOf("acquisitions/history", "acquisitions/history?metadataId=$movie").forEach { path ->
                    val text = send(admin, HttpMethod.Get, path).bodyAsText()
                    listOf("STARTED", "IMPORTED", RELEASE).forEach { text shouldContain it }
                    SECRETS.forEach { text shouldNotContain it }
                }
            }
        }

        test("another release takes the path of the present file, which can be restored") {
            val programs = FakeDownloadClients()
            val program = programs.qBittorrent
            integrationTest(LIBRARIES, downloadClients = programs, measure = { measured() }, timeout = 120.seconds) {
                val admin = signupAdmin()
                createClient(admin, DownloadClientType.QBITTORRENT)
                val movie = addMemento(admin)

                suspend fun download(
                    link: String,
                    release: String,
                    megabytes: Int,
                    count: Int,
                ) {
                    val target = AcquisitionTarget(movie)
                    val present = json.decodeFromString<PresentFilesResponse>(
                        send(admin, HttpMethod.Post, "acquisitions/present-files", json.encodeToString(PresentFilesBody(target, release)))
                            .bodyAsText(),
                    )
                    present.files.map { it.isOwn } shouldBe List(count - 1) { false }
                    val id = addDownload(admin, AddAcquisitionBody(target, link = link, replacedFiles = present.files))
                    val key = program.awaitDownload(count)
                    program.startLoading(key, release, megabytes)
                    awaitState(admin, id, AcquisitionState.DOWNLOADING)
                    program.finishLoading(fs, key, release, megabytes)
                    awaitState(admin, id, AcquisitionState.SEEDING)
                }
                download(LINK, RELEASE, megabytes = 16, count = 1)
                val present = findFiles(admin, movie).single()

                val better = "Memento.2000.1080p.BluRay.x264-OTHER"
                download(LINK.replace(HASH, HASH.reversed()).replace(RELEASE, better), better, megabytes = 20, count = 2)
                val replaced = findFiles(admin, movie).single()
                replaced.id shouldBe present.id
                replaced.filePath shouldBe present.filePath
                fs.findVideos().map { it.fileSize() }.filter { it == 20L * MEGABYTE } shouldHaveSize 1

                val recycled = get<RecycledFilesResponse>(admin, "acquisitions/recycled").files.single()
                recycled.sizeBytes shouldBe 16L * MEGABYTE
                recycled.deleteAt - recycled.movedAt shouldBe 7.days
                get<FilesInTheWay>(admin, "acquisitions/recycled/${recycled.id}/files-in-the-way").files.shouldBeEmpty()
                send(admin, HttpMethod.Post, "acquisitions/recycled/${recycled.id}/restore").status shouldBe HttpStatusCode.NoContent
                fs.getPath(checkNotNull(present.filePath)).fileSize() shouldBe 16L * MEGABYTE
                findFiles(admin, movie) shouldHaveSize 1
            }
        }

        test("files from Usenet move into the library, and nothing stays in the client") {
            val programs = FakeDownloadClients()
            val program = programs.sabnzbd
            integrationTest(LIBRARIES, downloadClients = programs, measure = { measured() }) {
                val admin = signupAdmin()
                createClient(admin, DownloadClientType.SABNZBD)
                val movie = addMemento(admin)
                val nzb = Base64.encode("<nzb></nzb>".encodeToByteArray())
                val id = addDownload(admin, AddAcquisitionBody(AcquisitionTarget(movie), file = nzb, fileName = "$RELEASE.nzb"))
                val key = program.awaitDownload()
                val folder = fs.getPath("/downloads/$RELEASE").createDirectories()
                // Its name says nothing, that of the release does.
                val source = folder.resolve("0f3c2a.mkv").apply { writeBytes(ByteArray(16 * MEGABYTE)) }
                program.update(key, ClientDownloadState.FINISHED) {
                    sizeBytes = 16L * MEGABYTE
                    this.folder = "$folder"
                    isFolderExclusive = true
                }
                awaitState(admin, id, AcquisitionState.FINISHED)
                fs.findVideos() shouldHaveSize 1
                findFiles(admin, movie) shouldHaveSize 1
                source.exists().shouldBeFalse()
                awaitValue("the removal from the client") {
                    graph.acquisitionTracker.wake()
                    Unit.takeIf { program.downloads.isEmpty() }
                }
            }
        }

        test("an import waits until somebody has chosen how files are named") {
            val programs = FakeDownloadClients()
            val program = programs.qBittorrent
            integrationTest(LIBRARIES, downloadClients = programs, measure = { measured() }) {
                val admin = signupAdmin()
                createClient(admin, DownloadClientType.QBITTORRENT)
                val movie = addMemento(admin, isNamed = false)
                val id = addDownload(admin, AddAcquisitionBody(AcquisitionTarget(movie), link = LINK))
                val key = program.awaitDownload()
                program.startLoading(key)
                awaitState(admin, id, AcquisitionState.DOWNLOADING)
                program.finishLoading(fs, key)
                val waiting = awaitState(admin, id, AcquisitionState.NEEDS_ATTENTION).acquisition
                waiting.action shouldBe AcquisitionAction.SET_UP_IMPORT
                fs.findVideos().shouldBeEmpty()

                saveNames(admin, findLibrary(admin, MediaKind.MOVIE))
                awaitState(admin, id, AcquisitionState.SEEDING)
                fs.findVideos() shouldHaveSize 1
            }
        }

        test("a server that was stopped goes on with a download and with an import") {
            val programs = FakeDownloadClients()
            val program = programs.qBittorrent
            TestStorage().use { storage ->
                lateinit var admin: String
                var id = AcquisitionId("")
                var movie = MetadataId("")
                integrationTest(LIBRARIES, downloadClients = programs, measure = { measured() }, storage = storage) {
                    admin = signupAdmin()
                    createClient(admin, DownloadClientType.QBITTORRENT)
                    movie = addMemento(admin)
                    id = addDownload(admin, AddAcquisitionBody(AcquisitionTarget(movie), link = LINK))
                    program.startLoading(program.awaitDownload())
                    awaitState(admin, id, AcquisitionState.DOWNLOADING)
                }
                program.finishLoading(storage.fs, "added-1")

                // Stops in the middle of the import.
                val isMeasuring = CompletableDeferred<Unit>()
                val measure: MeasureFile = {
                    isMeasuring.complete(Unit)
                    awaitCancellation()
                }
                integrationTest(LIBRARIES, downloadClients = programs, measure = measure, storage = storage) {
                    awaitState(admin, id, AcquisitionState.IMPORTING)
                    awaitValue("the import") { Unit.takeIf { isMeasuring.isCompleted } }
                }

                integrationTest(LIBRARIES, downloadClients = programs, measure = { measured() }, storage = storage) {
                    awaitState(admin, id, AcquisitionState.SEEDING)
                    fs.findVideos() shouldHaveSize 1
                    findFiles(admin, movie) shouldHaveSize 1
                    val events = get<AcquisitionDetails>(admin, "acquisitions/$id").events
                    events.count { it.kind == AcquisitionEventKind.IMPORTED } shouldBe 1
                }
                program.requests shouldHaveSize 1
            }
        }

        test("a title is only stored once, however often it's added") {
            integrationTest(LIBRARIES) {
                val admin = signupAdmin()
                val movies = findLibrary(admin, MediaKind.MOVIE)
                val shows = findLibrary(admin, MediaKind.TV)

                suspend fun add(
                    remoteId: String,
                    library: LibraryId,
                ) = send(admin, HttpMethod.Post, "wanted", json.encodeToString(AddWantedBody(remoteId, WantedVersion(libraryId = library))))

                val answers = coroutineScope { List(4) { async { add(MEMENTO, movies) } }.awaitAll() } + add(MEMENTO, movies)
                answers.map { it.status }.distinct() shouldBe listOf(HttpStatusCode.OK)
                val titles = answers.map { it.body<WantedTitleInfo>() }
                titles.map { it.metadataId }.distinct() shouldHaveSize 1
                titles.last().versions shouldHaveSize 1
                db.fetchCount(METADATA, METADATA.REMOTE_ID.eq(MEMENTO)) shouldBe 1

                repeat(2) { add("wire:tv:250307", shows).status shouldBe HttpStatusCode.OK }
                db.fetchCount(METADATA, METADATA.REMOTE_ID.eq("wire:tv:250307")) shouldBe 1

                add(MEMENTO, shows).shouldFailWith(HttpStatusCode.Forbidden, AcquisitionProblem.LIBRARY_NOT_ALLOWED)
                // A season isn't added on its own.
                add("wire:tv:250307-1", shows).shouldFailWith(HttpStatusCode.BadRequest, AcquisitionProblem.TITLE_NOT_SUPPORTED)
                val wrongProfile = """{"remoteId":"$MEMENTO","version":{"libraryId":"$movies","qualityProfileId":"unknown"}}"""
                send(admin, HttpMethod.Post, "wanted", wrongProfile).status shouldBe HttpStatusCode.UnprocessableEntity
                send(admin, HttpMethod.Get, "wanted/lookup?query=Memento&kind=MUSIC").status shouldBe HttpStatusCode.UnprocessableEntity
            }
        }

        test("the pictures of a new movie are loaded, although it has no file yet") {
            val asked = CopyOnWriteArrayList<String>()
            integrationTest(
                LIBRARIES,
                wireHandler = { request ->
                    asked += request.url.encodedPath
                    null
                },
            ) {
                val admin = signupAdmin()
                val body = AddWantedBody(MEMENTO, WantedVersion(libraryId = findLibrary(admin, MediaKind.MOVIE)))
                send(admin, HttpMethod.Post, "wanted", json.encodeToString(body)).status shouldBe HttpStatusCode.OK
                // The addresses of the pictures are asked for again.
                awaitValue("the pictures") { Unit.takeIf { asked.count { it == "/movie/77" } == 2 } }
            }
        }

        test("a title that the provider doesn't have isn't taken for a broken connection") {
            var status = HttpStatusCode.NotFound
            integrationTest(LIBRARIES, wireHandler = { respondError(status) }) {
                val admin = signupAdmin()
                val movies = findLibrary(admin, MediaKind.MOVIE)

                suspend fun add(remoteId: String) =
                    send(admin, HttpMethod.Post, "wanted", json.encodeToString(AddWantedBody(remoteId, WantedVersion(libraryId = movies))))
                add(MEMENTO).shouldFailWith(HttpStatusCode.NotFound, AcquisitionProblem.TITLE_NOT_FOUND)
                add("other:movie:77").shouldFailWith(HttpStatusCode.NotFound, AcquisitionProblem.TITLE_NOT_FOUND)
                status = HttpStatusCode.BadGateway
                add(MEMENTO).shouldFailWith(HttpStatusCode.BadGateway, AcquisitionProblem.PROVIDER_UNREACHABLE)
            }
        }

        test("limited users neither see nor change downloads outside of their limits") {
            integrationTest {
                val admin = signupAdmin()
                val content = addDownloads()
                val access = ContentAccess(setOf(content.library), maxAge = 12)
                val limited = signup("limited", createInvite(admin, access, Permission.ManageTorrents))
                val unlimited = signup("unlimited", createInvite(admin, ContentAccess.All, Permission.ManageTorrents))
                val viewer = signupInvited(admin, "viewer", ContentAccess.All)
                val lists = listOf("acquisitions", "acquisitions/history", "acquisitions/recycled", "blocked-releases", "wanted")
                lists.forEach { path ->
                    withClue(path) {
                        val text = send(limited, HttpMethod.Get, path).bodyAsText()
                        text shouldContain "visible"
                        text shouldNotContain "hidden"
                        send(unlimited, HttpMethod.Get, path).bodyAsText() shouldContain "hidden"
                        send(viewer, HttpMethod.Get, path).status shouldBe HttpStatusCode.Forbidden
                    }
                }
                val libraries = send(limited, HttpMethod.Get, "acquisitions/libraries").bodyAsText()
                libraries shouldContain content.library.value
                libraries shouldNotContain content.hiddenLibrary.value

                send(limited, HttpMethod.Get, "acquisitions/visible").status shouldBe HttpStatusCode.OK
                send(limited, HttpMethod.Get, "wanted/visible").status shouldBe HttpStatusCode.OK
                val files = json.encodeToString(AssignFilesBody(emptyList()))
                val settings = json.encodeToString(UpdateWantedBody(versions = listOf(WantedVersion(libraryId = content.library))))
                listOf("hidden-by-age", "hidden-by-library").forEach { id ->
                    val version = WantedTitleDao(db)
                        .find(MetadataId(id))
                        .shouldNotBeNull()
                        .versions
                        .single()
                    val search = json.encodeToString(SearchWantedBody(listOf(WantedKey(version.id, version.metadataId))))
                    val requests = listOf(
                        Triple(HttpMethod.Get, "acquisitions/$id", null),
                        Triple(HttpMethod.Get, "acquisitions/$id/files", null),
                        Triple(HttpMethod.Put, "acquisitions/$id/files", files),
                        Triple(HttpMethod.Post, "acquisitions/$id/pause", null),
                        Triple(HttpMethod.Post, "acquisitions/$id/resume", null),
                        Triple(HttpMethod.Post, "acquisitions/$id/retry", null),
                        Triple(HttpMethod.Delete, "acquisitions/$id", null),
                        Triple(HttpMethod.Get, "acquisitions/recycled/$id/files-in-the-way", null),
                        Triple(HttpMethod.Post, "acquisitions/recycled/$id/restore", null),
                        Triple(HttpMethod.Delete, "blocked-releases/${content.blocked.getValue(id)}", null),
                        Triple(HttpMethod.Get, "wanted/$id", null),
                        Triple(HttpMethod.Put, "wanted/$id", settings),
                        Triple(HttpMethod.Delete, "wanted/$id", null),
                        Triple(HttpMethod.Put, "wanted/$id/file", json.encodeToString(ChooseFileBody(version.id, MediaLinkId("file")))),
                        Triple(HttpMethod.Post, "wanted/search", search),
                        Triple(HttpMethod.Get, "wanted/suggestions/$id", null),
                        Triple(HttpMethod.Post, "wanted/suggestions/$id", null),
                        Triple(HttpMethod.Delete, "wanted/suggestions/$id", null),
                    )
                    requests.forEach { (method, path, body) ->
                        withClue("${method.value} $path") {
                            send(limited, method, path, body).status shouldBe HttpStatusCode.NotFound
                            send(viewer, method, path, body).status shouldBe HttpStatusCode.Forbidden
                        }
                    }
                    // It would tell that the server has it.
                    val body = AddWantedBody(id, WantedVersion(libraryId = content.library))
                    send(limited, HttpMethod.Post, "wanted", json.encodeToString(body))
                        .shouldFailWith(HttpStatusCode.NotFound, AcquisitionProblem.TITLE_NOT_FOUND)
                    AcquisitionDao(db).find(AcquisitionId(id))?.state shouldBe AcquisitionState.NEEDS_ATTENTION
                    val unmonitored = json.encodeToString(UpdateMonitoringBody(listOf(MetadataId(id)), isMonitored = false))
                    send(limited, HttpMethod.Put, "wanted/monitoring", unmonitored).status shouldBe HttpStatusCode.NoContent
                    send(limited, HttpMethod.Post, "wanted/monitoring/preview", unmonitored).body<MonitoringPreview>() shouldBe
                        MonitoringPreview()
                    WantedTitleDao(db).find(MetadataId(id))?.versions?.map { it.isMonitored } shouldBe listOf(true)
                    ReleaseSearchDao(db).find(ReleaseSearchId(id)).shouldNotBeNull()
                }

                val otherLibrary = AddWantedBody("visible", WantedVersion(libraryId = content.hiddenLibrary))
                send(limited, HttpMethod.Post, "wanted", json.encodeToString(otherLibrary))
                    .shouldFailWith(HttpStatusCode.Forbidden, AcquisitionProblem.LIBRARY_NOT_ALLOWED)
                // The provider doesn't know the limits.
                listOf("wanted/lookup?query=Memento&kind=MOVIE", "wanted/lookup/$MEMENTO").forEach { path ->
                    send(limited, HttpMethod.Get, path).status shouldBe HttpStatusCode.Forbidden
                    send(unlimited, HttpMethod.Get, path).status shouldBe HttpStatusCode.OK
                }
                val target = json.encodeToString(AcquisitionTarget(MetadataId("visible")))
                send(limited, HttpMethod.Post, "client-downloads/client/abc/import", target).status shouldBe HttpStatusCode.Forbidden
                send(unlimited, HttpMethod.Get, "library-imports").status shouldBe HttpStatusCode.Forbidden
            }
        }

        test("versions in libraries that a user can't see stay when the user changes a title") {
            integrationTest {
                val admin = signupAdmin()
                val content = addDownloads()
                val wanted = WantedTitleDao(db)
                val visible = MetadataId("visible")
                wanted.add(createWantedTitle(visible), createWantedVersion(visible, content.hiddenLibrary, index = 2))
                val limited = signup("limited", createInvite(admin, ContentAccess(setOf(content.library)), Permission.ManageTorrents))

                val own = get<WantedTitleInfo>(limited, "wanted/visible").versions.single()
                own.libraryId shouldBe content.library
                own.isMonitored shouldBe true
                val unmonitored = WantedVersion(own.id, own.libraryId, qualityProfileId = own.qualityProfileId)
                val body = json.encodeToString(UpdateWantedBody(versions = listOf(unmonitored)))
                send(limited, HttpMethod.Put, "wanted/visible", body).status shouldBe HttpStatusCode.OK
                wanted.find(visible).shouldNotBeNull().run {
                    versions.map { it.libraryId }.toSet() shouldBe setOf(content.library, content.hiddenLibrary)
                    versions.associate { it.libraryId to it.isMonitored } shouldBe
                        mapOf(content.library to false, content.hiddenLibrary to true)
                }
                send(limited, HttpMethod.Delete, "wanted/visible").status shouldBe HttpStatusCode.NoContent
                wanted
                    .find(visible)
                    .shouldNotBeNull()
                    .versions
                    .map { it.libraryId } shouldBe listOf(content.hiddenLibrary)
            }
        }

        test("a read-only key sees downloads, but changes nothing") {
            integrationTest {
                val admin = signupAdmin()
                val content = addDownloads()
                val keyBody = json.encodeToString(CreateApiKeyBody("Dashboard", isReadOnly = true))
                val key = send(admin, HttpMethod.Post, "api-keys", keyBody).body<CreateApiKeyResponse>().key

                suspend fun send(
                    method: HttpMethod,
                    path: String,
                ): HttpStatusCode =
                    client
                        .request("/api/$path") {
                            this.method = method
                            header(API_KEY_HEADER, key)
                            if (method == HttpMethod.Post || method == HttpMethod.Put) {
                                contentType(ContentType.Application.Json)
                                setBody("{}")
                            }
                        }.status
                val pages =
                    listOf(
                        "acquisitions",
                        "acquisitions/visible",
                        "acquisitions/history",
                        "wanted",
                        "wanted/visible",
                        "automation",
                        "library-imports",
                    )
                pages.forEach { path ->
                    withClue(path) { send(HttpMethod.Get, path) shouldBe HttpStatusCode.OK }
                }
                listOf(
                    HttpMethod.Post to "acquisitions",
                    HttpMethod.Post to "acquisitions/visible/pause",
                    HttpMethod.Post to "acquisitions/visible/resume",
                    HttpMethod.Post to "acquisitions/visible/retry",
                    HttpMethod.Put to "acquisitions/visible/files",
                    HttpMethod.Delete to "acquisitions/visible",
                    HttpMethod.Post to "acquisitions/recycled/visible/restore",
                    HttpMethod.Delete to "blocked-releases/${content.blocked.getValue("visible")}",
                    HttpMethod.Post to "client-downloads/client/abc/import",
                    HttpMethod.Post to "wanted",
                    HttpMethod.Put to "wanted/visible",
                    HttpMethod.Delete to "wanted/visible",
                    HttpMethod.Put to "wanted/visible/file",
                    HttpMethod.Put to "wanted/monitoring",
                    HttpMethod.Post to "wanted/search",
                    HttpMethod.Post to "wanted/suggestions/visible",
                    HttpMethod.Delete to "wanted/suggestions/visible",
                    HttpMethod.Put to "automation",
                    HttpMethod.Post to "automation/pause",
                    HttpMethod.Post to "automation/resume",
                    HttpMethod.Put to "library-imports/${content.library}",
                    HttpMethod.Delete to "library-imports/${content.library}",
                ).forEach { (method, path) ->
                    withClue("${method.value} $path") { send(method, path) shouldBe HttpStatusCode.Forbidden }
                }
                AcquisitionDao(db).find(AcquisitionId("visible"))?.state shouldBe AcquisitionState.NEEDS_ATTENTION
                WantedTitleDao(db).find(MetadataId("visible")).shouldNotBeNull()
            }
        }

        test("limited users and read-only keys can't see or change what is monitored of a hidden show") {
            integrationTest {
                val admin = signupAdmin()
                val titles = TestLibrary(db)
                val airedAt = Clock.System.now() - 900.days
                val shows = listOf("visible" to 12, "hidden-by-age" to 18).map { (id, age) ->
                    titles.addShow(id, mapOf(1 to 2), hasFile = { _, number -> number == 1 }, airedAt = airedAt, minAge = age)
                }
                val library = titles.libraryId(MediaKind.TV)
                val body = UpdateMonitoringBody(shows, isMonitored = true, rule = MonitoringRule.ALL)
                send(admin, HttpMethod.Put, "wanted/monitoring", json.encodeToString(body)).status shouldBe HttpStatusCode.NoContent
                val access = ContentAccess(setOf(library), maxAge = 12)
                val limited = signup("limited", createInvite(admin, access, Permission.ManageTorrents))
                val viewer = signupInvited(admin, "viewer", ContentAccess.All)

                val list = send(limited, HttpMethod.Get, "wanted?kind=TV").bodyAsText()
                list shouldContain "visible"
                list shouldNotContain "hidden"
                get<WantedEpisodesResponse>(limited, "wanted/visible/episodes").items.map { it.number } shouldBe listOf(1, 2)

                val hidden = "hidden-by-age"
                val version = WantedTitleDao(db)
                    .find(MetadataId(hidden))
                    .shouldNotBeNull()
                    .versions
                    .single()
                val change = json.encodeToString(UpdateEpisodesBody(seasons = setOf(1), isMonitored = false))
                val searches = listOf("$hidden-s1", "$hidden-s1e2").map { id ->
                    Triple(
                        HttpMethod.Post,
                        "wanted/search",
                        json.encodeToString(SearchWantedBody(listOf(WantedKey(version.id, MetadataId(id))))),
                    )
                }
                val requests = searches + listOf(
                    Triple(HttpMethod.Get, "wanted/$hidden/episodes", null),
                    Triple(HttpMethod.Put, "wanted/$hidden/episodes", change),
                    Triple(HttpMethod.Post, "wanted/$hidden/episodes/preview", change),
                    Triple(HttpMethod.Post, "wanted/$hidden/preview", json.encodeToString(UpdateWantedBody(versions = emptyList()))),
                    Triple(HttpMethod.Put, "wanted/$hidden/name", json.encodeToString(UpdateNamesakeBody(hasNamesake = true))),
                )
                requests.forEach { (method, path, text) ->
                    withClue("${method.value} $path") {
                        send(limited, method, path, text).status shouldBe HttpStatusCode.NotFound
                        send(viewer, method, path, text).status shouldBe HttpStatusCode.Forbidden
                    }
                }
                val keyBody = json.encodeToString(CreateApiKeyBody("Dashboard", isReadOnly = true))
                val key = send(admin, HttpMethod.Post, "api-keys", keyBody).body<CreateApiKeyResponse>().key
                listOf(
                    HttpMethod.Get to "episodes",
                    HttpMethod.Put to "episodes",
                    HttpMethod.Post to "episodes/preview",
                    HttpMethod.Post to "preview",
                    HttpMethod.Put to "name",
                ).forEach { (method, path) ->
                    val status = client
                        .request("/api/wanted/visible/$path") {
                            this.method = method
                            header(API_KEY_HEADER, key)
                            if (method != HttpMethod.Get) {
                                contentType(ContentType.Application.Json)
                                setBody("{}")
                            }
                        }.status
                    withClue("${method.value} $path") {
                        status shouldBe if (method == HttpMethod.Get) HttpStatusCode.OK else HttpStatusCode.Forbidden
                    }
                }
                WantedItemDao(db).findByVersions(listOf(version.id)).map { it.isMonitored } shouldBe listOf(true, true)
            }
        }

        test("what isn't valid is refused with a reason, but without the link") {
            val programs = FakeDownloadClients()
            integrationTest(LIBRARIES, downloadClients = programs) {
                val admin = signupAdmin()
                val movie = addMemento(admin)

                suspend fun add(
                    link: String,
                    id: MetadataId = movie,
                ): HttpResponse {
                    val body = json.encodeToString(AddAcquisitionBody(AcquisitionTarget(id), link = link))
                    val response = send(admin, HttpMethod.Post, "acquisitions", body)
                    response.bodyAsText() shouldNotContain PASSKEY
                    return response
                }
                // There is no client yet.
                add(LINK).shouldFailWith(HttpStatusCode.BadGateway, AcquisitionProblem.CLIENT)
                createClient(admin, DownloadClientType.QBITTORRENT)
                add("magnet:?dn=$PASSKEY").shouldFailWith(HttpStatusCode.UnprocessableEntity, AcquisitionProblem.CLIENT)
                add(LINK, MetadataId("unknown")).shouldFailWith(HttpStatusCode.NotFound, AcquisitionProblem.TITLE_NOT_FOUND)
                send(admin, HttpMethod.Post, "acquisitions", "{}").status shouldBe HttpStatusCode.UnprocessableEntity
                send(admin, HttpMethod.Get, "acquisitions?state=UNKNOWN").status shouldBe HttpStatusCode.UnprocessableEntity
                send(admin, HttpMethod.Delete, "acquisitions/unknown?withFiles=maybe").status shouldBe HttpStatusCode.UnprocessableEntity
                send(admin, HttpMethod.Get, "acquisitions/unknown")
                    .shouldFailWith(HttpStatusCode.NotFound, AcquisitionProblem.DOWNLOAD_NOT_FOUND)
                programs.qBittorrent.requests.shouldBeEmpty()

                // Older clients send the target without anything around it.
                val target = AcquisitionTarget(MetadataId("unknown"))
                for (body in listOf(json.encodeToString(target), json.encodeToString(ImportDownloadBody(target)))) {
                    send(admin, HttpMethod.Post, "client-downloads/client/abc/import", body)
                        .shouldFailWith(HttpStatusCode.NotFound, AcquisitionProblem.TITLE_NOT_FOUND)
                }
                send(admin, HttpMethod.Post, "client-downloads/client/abc/import", "{}").status shouldBe
                    HttpStatusCode.UnprocessableEntity
                // They can't say which files a person has seen.
                send(admin, HttpMethod.Post, "acquisitions/unknown/retry?replace=true")
                    .shouldFailWith(HttpStatusCode.Conflict, AcquisitionProblem.NOT_POSSIBLE_NOW)
                send(admin, HttpMethod.Get, "acquisitions/unknown/files-in-the-way")
                    .shouldFailWith(HttpStatusCode.NotFound, AcquisitionProblem.DOWNLOAD_NOT_FOUND)
                send(admin, HttpMethod.Post, "acquisitions/unknown/replace", json.encodeToString(FilesInTheWay()))
                    .shouldFailWith(HttpStatusCode.NotFound, AcquisitionProblem.DOWNLOAD_NOT_FOUND)

                val names = json.encodeToString(LibraryImportSettings(FileNamePatterns("{Movie Title}", "{Unknown Token}")))
                val library = findLibrary(admin, MediaKind.MOVIE)
                send(admin, HttpMethod.Put, "library-imports/$library", names).run {
                    status shouldBe HttpStatusCode.BadRequest
                    bodyAsText() shouldContain "UNKNOWN_TOKEN"
                }
                send(admin, HttpMethod.Put, "library-imports/unknown", json.encodeToString(NAMES)).status shouldBe HttpStatusCode.NotFound
            }
        }
    })

private class Downloads(
    val library: LibraryId,
    val hiddenLibrary: LibraryId,
    /** The ids of blocked releases by their titles. */
    val blocked: Map<String, Int>,
)

/** A download, wanted title, replaced file and blocked release for each movie, whose ids are those of the movies. */
private suspend fun IntegrationTestScope.addDownloads(): Downloads {
    val titles = TestLibrary(db)
    val movies = listOf(
        titles.addMovie("visible", minAge = 12),
        titles.addMovie("hidden-by-age", minAge = 18),
    )
    val library = titles.libraryId(MediaKind.MOVIE)
    val hiddenDirectory = titles.addDirectory(MediaKind.MOVIE)
    val hiddenLibrary = checkNotNull(hiddenDirectory.libraryId)
    val hidden = titles.addMovie("hidden-by-library", hasFile = false, minAge = 6)
    titles.addFile(hidden, directory = hiddenDirectory)

    val now = Clock.System.now()
    val acquisitions = AcquisitionDao(db)
    // Nobody can see one without a title except those who see everything.
    acquisitions.insert(createAcquisition("hidden-without-title", state = AcquisitionState.NEEDS_ATTENTION), emptyList())
    val blocked = (movies.map { it to library } + (hidden to hiddenLibrary)).associate { (id, libraryId) ->
        acquisitions.insert(createAcquisition(id.value, id, libraryId, AcquisitionState.NEEDS_ATTENTION), listOf(id))
        val version = WantedTitleDao(db).add(createWantedTitle(id), createWantedVersion(id, libraryId))
        val item = createWantedItem(version)
        WantedItemDao(db).save(listOf(item))
        val suggestion = createReleaseSearch(ReleaseSearchId(id.value), version)
            .copy(purpose = StoredSearchPurpose.SUGGESTED, searchedAt = now, foundAt = now)
        StoredReleaseDao(db).save(listOf(item.key), suggestion, listOf(createReleaseSearchResult(suggestion.id, 1)))
        RecycledFileDao(db).insert(createRecycledFile(id.value, libraryId, id).copy(movedAt = now, deleteAt = now + 7.days))
        db.execute(
            "INSERT INTO blocked_release (metadata_id, library_id, protocol, release_title, reason, blocked_at) " +
                "VALUES (?, ?, 'TORRENT', ?, 'STALLED', ?)",
            id.value,
            libraryId.value,
            "$id release",
            "$now",
        )
        id.value to checkNotNull(db.fetchValue("SELECT max(id) FROM blocked_release")).toString().toInt()
    }
    return Downloads(library, hiddenLibrary, blocked)
}
