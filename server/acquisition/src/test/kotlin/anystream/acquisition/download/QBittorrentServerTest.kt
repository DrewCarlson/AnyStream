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
package anystream.acquisition.download

import anystream.acquisition.provider.DownloadSource
import anystream.models.api.PathMapping
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.longs.shouldBeGreaterThan
import io.kotest.matchers.longs.shouldBeInRange
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.parametersOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import qbittorrent.QBittorrentClient
import qbittorrent.models.QBittorrentPrefs
import qbittorrent.models.ShareLimits
import qbittorrent.models.preferences.MaxRatioAction
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.moveTo
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private const val PASSWORD = "adminadmin"
private const val CATEGORY = "anystream"
private const val KB = 1_024

private fun environment(name: String): String? = System.getenv("QBITTORRENT_TEST_$name")?.ifEmpty { null }

/**
 * Against a real qBittorrent. It's started by src/test/docker/qbittorrent.sh, which also sets the variables that
 * this needs. Does nothing without them.
 */
class QBittorrentServerTest :
    FunSpec({
        val url = environment("URL")
        if (url == null) {
            xtest("qBittorrent isn't there, see src/test/docker/qbittorrent.sh") {}
        } else {
            testServer(url)
        }
    })

private fun FunSpec.testServer(url: String) {
    val server = RealQBittorrent(url)
    val client = server.connect()

    beforeSpec { server.setUp() }
    afterTest { server.removeAll() }
    afterSpec {
        client.close()
        server.close()
    }

    test("it's checked") {
        val status = client.check()
        println("Testing qBittorrent ${status.version}")
        status.folder shouldBe "/downloads/$CATEGORY"
        status.freeBytes.shouldNotBeNull() shouldBeGreaterThan 0
        status.categories shouldContain CATEGORY
        status.isCategoryMissing shouldBe false
        status.removesDownloads shouldBe false
        status.warnings.shouldBeEmpty()

        // An invalid name for a category.
        server.connect(category = "any//stream").use { it.check().isCategoryMissing shouldBe true }
    }

    test("a magnet link waits, is loaded without some of its files, and can be linked") {
        val torrent = server.seed(
            "Magnet",
            "Movie.mkv" to 700 * KB,
            "Extras/Trailer.mkv" to 400 * KB,
            "Info.txt" to 3 * KB,
        )
        val request = torrent.toRequest("magnet", isMagnet = true)
        client.add(request) shouldBe torrent.hash
        val added = client.find(tag = request.tag).single()
        added.state shouldBe ClientDownloadState.LOADING_METADATA
        added.isPrivate.shouldBeNull()
        added.folder shouldBe "/downloads/temp"
        client.findFiles(added.id).shouldBeEmpty()

        // The answer to the first one could have been lost.
        client.add(request) shouldBe torrent.hash
        listOf(true, false).forEach { isMagnet ->
            shouldThrow<AlreadyAddedException> { client.add(torrent.toRequest("other", isMagnet)) }.id shouldBe torrent.hash
        }

        val waiting = server.load(client, request.tag) { it.state == ClientDownloadState.WAITING_FOR_START }
        waiting.isPrivate shouldBe false
        waiting.isOwn shouldBe true
        waiting.sizeBytes shouldBe 1_103 * KB
        waiting.leftBytes shouldBe 1_103 * KB
        waiting.secondsLeft.shouldBeNull()
        waiting.infoHashes shouldBe setOf(torrent.hash)
        val files = client.findFiles(waiting.id)
        files.map { it.path } shouldContainExactly torrent.files.map { "Magnet/${it.path}" }
        files.map { it.sizeBytes } shouldContainExactly torrent.files.map { it.content.size.toLong() }
        files.all { it.isWanted && it.leftBytes == it.sizeBytes } shouldBe true

        client.start(waiting.id, skippedFiles = setOf(1))
        val done = server.load(client, request.tag)
        done.state shouldBe ClientDownloadState.SEEDING
        done.folder shouldBe "/downloads/$CATEGORY"
        done.leftBytes shouldBe 0
        // Pieces that are shared with other files are loaded as a whole.
        done.sizeBytes shouldBeInRange 703L * KB..735L * KB
        done.addedAt.shouldNotBeNull()
        client.findFiles(done.id).map { it.isWanted } shouldContainExactly listOf(true, false, true)
        server.pathOf(done, "Magnet/Extras/Trailer.mkv").exists() shouldBe false
        server.checkFiles(client, done, torrent)

        client.remove(done.id, withFiles = true)
        client.awaitGone(request.tag)
        eventually { !server.pathOf(done, "Magnet").exists() }
        // Its tag would stay in the list of qBittorrent forever.
        server.admin.getTags() shouldNotContain request.tag
    }

    test("a private torrent file is paused, continues after a restart and is moved by a person") {
        val torrent = server.seed("Private", "Movie.mkv" to 6_000 * KB, isPrivate = true)
        val request = torrent.toRequest("private")
        client.add(request) shouldBe torrent.hash
        client.await(request.tag) { it.state == ClientDownloadState.WAITING_FOR_START }.isPrivate shouldBe true
        client.findFiles(torrent.hash).single().path shouldBe "Private/Movie.mkv"

        server.admin.setTorrentDownloadLimit(listOf(torrent.hash), 300L * KB)
        client.start(torrent.hash)
        client.await(request.tag) { it.state == ClientDownloadState.STALLED }
        val loading = server.load(client, request.tag) {
            it.state == ClientDownloadState.DOWNLOADING && it.bytesPerSecond > 0 && it.secondsLeft != null && it.leftBytes < it.sizeBytes
        }
        loading.folder shouldBe "/downloads/temp"
        loading.seeders shouldBe 1
        loading.isPrivate shouldBe true

        client.pause(torrent.hash)
        val paused = client.await(request.tag) { it.state == ClientDownloadState.PAUSED }
        client.resume(torrent.hash)
        server.load(client, request.tag) { it.leftBytes < paused.leftBytes }

        server.restart()
        // Without a new check of the login.
        val restarted = client.awaitAnswer(request.tag)
        restarted.id shouldBe torrent.hash
        println(
            "After the restart: ${restarted.state} with ${restarted.leftBytes} of ${restarted.sizeBytes} bytes left, before ${paused.leftBytes}",
        )
        client.await(request.tag) { it.state != ClientDownloadState.CHECKING && it.leftBytes <= paused.leftBytes }
        server.admin.setTorrentDownloadLimit(listOf(torrent.hash), 0)
        server.checkFiles(client, server.load(client, request.tag), torrent)

        server.admin.recheckTorrents(listOf(torrent.hash))
        val states = client.watch(request.tag, 3.seconds)
        println("While it's checked: $states")
        client.await(request.tag) { it.state.isComplete }.folder shouldBe "/downloads/$CATEGORY"

        // A person moves it, with another category.
        server.admin.createCategory("movies", "")
        server.admin.setTorrentCategory(listOf(torrent.hash), "movies")
        server.admin.setTorrentLocation(listOf(torrent.hash), "/downloads/by hand")
        println("While it's moved: ${client.watch(request.tag, 1.seconds)}")
        val moved = client.await(request.tag) { it.state.isComplete && it.category == "movies" }
        moved.isOwn shouldBe false
        moved.folder shouldBe "/downloads/by hand"
        server.checkFiles(client, moved, torrent)
        client.list(onlyOwn = true).shouldBeEmpty()
        client.list(onlyOwn = false).single().id shouldBe torrent.hash

        client.pause(moved.id)
        client.await(request.tag) { it.state == ClientDownloadState.FINISHED }
        client.remove(moved.id, withFiles = false)
        client.awaitGone(request.tag)
        server.pathOf(moved, "Private/Movie.mkv").exists() shouldBe true
    }

    test("a category below the one of the server isn't its own") {
        val torrent = server.seed("Below", "Movie.mkv" to 20 * KB)
        client.add(torrent.toRequest("below"))
        server.admin.createCategory("$CATEGORY/other", "")
        server.admin.setTorrentCategory(listOf(torrent.hash), "$CATEGORY/other")
        client.await(OWN + "below") { it.category == "$CATEGORY/other" }.isOwn shouldBe false
        client.list(onlyOwn = true).shouldBeEmpty()
    }

    test("a torrent with two hashes is found by both, also when its id changes") {
        val torrent = server.seed("Hybrid", "Info.txt" to 100, "Movie.mkv" to 300 * KB, isHybrid = true)
        val shortV2 = torrent.hashV2.take(40)
        val request = torrent.toRequest("hybrid", isMagnet = true)
        client.add(request) shouldBe torrent.hash
        val waiting = server.load(client, request.tag) { it.state == ClientDownloadState.WAITING_FOR_START }
        println("The id of a hybrid torrent changes: ${waiting.id != torrent.hash}")
        waiting.id shouldBe if (server.knowsVersion2()) shortV2 else torrent.hash
        waiting.infoHashes shouldBe setOfNotNull(torrent.hash, shortV2.takeIf { server.knowsVersion2() })
        client.find(infoHashes = setOf(torrent.hash)).single().id shouldBe waiting.id
        shouldThrow<AlreadyAddedException> { client.add(torrent.toRequest("other")) }.id shouldBe waiting.id
        findTorrentFileHashes(torrent.content) shouldBe setOf(torrent.hash, shortV2)

        // The server can still have the old one.
        client.findFiles(torrent.hash).map { it.path } shouldContainExactly listOf("Hybrid/Info.txt", "Hybrid/Movie.mkv")
        client.start(torrent.hash)
        server.checkFiles(client, server.load(client, request.tag), torrent)
        client.remove(torrent.hash, withFiles = true)
        client.awaitGone(request.tag)
    }

    test("a torrent of version 2 only is refused by a qBittorrent that doesn't know it") {
        val torrent = TestTorrent("New", listOf(TestTorrentFile("Movie.mkv", randomBytes(100 * KB))), hasVersion1 = false)
        findMagnetHashes(torrent.magnetLinkV2) shouldBe setOf(torrent.hashV2.take(40))
        listOf(DownloadSource.ofMagnetLink(torrent.magnetLinkV2), DownloadSource.ofTorrentFile(torrent.content)).forEach { source ->
            val request = DownloadRequest(source, OWN + "new", "New").apply { waitsForStart = true }
            if (server.knowsVersion2()) {
                client.add(request) shouldBe torrent.hashV2.take(40)
                client.remove(torrent.hashV2, withFiles = true)
                client.awaitGone(request.tag)
            } else {
                val problem = shouldThrow<DownloadClientException> { client.add(request) }.problem
                (problem == DownloadClientProblem.REFUSED || problem == DownloadClientProblem.INVALID_SOURCE) shouldBe true
            }
        }
    }

    test("special characters and long names") {
        val long = "n".repeat(200) + ".mkv"
        val torrent = server.seed(
            "Sp: \"é\" 日本 [x]+&%20#",
            "Movie: 'a' <b>|?* ü 日本 (1).mkv" to 40 * KB,
            ".hidden/ a  b .txt" to 1 * KB,
            "${"d".repeat(120)}/$long" to 20 * KB,
        )
        val request = torrent.toRequest("special").apply { folder = "/downloads/any stream é/#1 & %41" }
        client.add(request)
        client.start(torrent.hash)
        val done = server.load(client, request.tag)
        done.name shouldBe torrent.name
        done.folder shouldBe request.folder
        server.checkFiles(client, done, torrent)
    }

    test("incomplete files with another ending are complete when it says so") {
        server.admin.setPreferences {
            set(QBittorrentPrefs::incompleteFilesExt, true)
            set(QBittorrentPrefs::tempPathEnabled, false)
        }
        val files = List(60) { "Folder/$it.mkv" to 40 * KB }.toTypedArray()
        val torrent = server.seed("Many", *files)
        val request = torrent.toRequest("many")
        client.add(request)
        client.start(torrent.hash)
        // The names on the disk have another ending, but not those that it tells.
        client.findFiles(torrent.hash).map { it.path } shouldContainExactly torrent.files.map { "Many/${it.path}" }
        server.checkFiles(client, server.load(client, request.tag, interval = 5.milliseconds), torrent)
    }

    test("files that are gone") {
        val torrent = server.seed("Gone", "Movie.mkv" to 100 * KB)
        val request = torrent.toRequest("gone")
        client.add(request)
        client.start(torrent.hash)
        val done = server.load(client, request.tag)
        server.pathOf(done, "Gone").deleteRecursively()
        // Docker on a Mac shows it to qBittorrent a moment later.
        delay(2.seconds)
        server.restart()
        client.awaitAnswer(request.tag)
        val gone = client.await(request.tag) { it.state == ClientDownloadState.FILES_MISSING }
        gone.folder shouldBe "/downloads/$CATEGORY"
    }

    test("files that were away for a while") {
        val torrent = server.seed("Away", "Movie.mkv" to 100 * KB)
        val request = torrent.toRequest("away")
        client.add(request)
        client.start(torrent.hash)
        val folder = server.pathOf(server.load(client, request.tag), "Away")
        val other = folder.resolveSibling("Moved")
        folder.moveTo(other)
        delay(2.seconds)
        server.restart()
        client.awaitAnswer(request.tag)
        client.await(request.tag) { it.state == ClientDownloadState.FILES_MISSING }
        other.moveTo(folder)
        delay(2.seconds)
        client.retry(torrent.hash)
        client.await(request.tag) { it.state == ClientDownloadState.SEEDING }.leftBytes shouldBe 0
    }

    test("a folder that can't be written or is full") {
        server.admin.setPreferences { set(QBittorrentPrefs::tempPathEnabled, false) }
        listOf(
            Triple("/readonly", ClientDownloadFailure.NO_ACCESS, "Read-only file system"),
            Triple("/small", ClientDownloadFailure.DISK_FULL, "No space left on device"),
        ).forEach { (folder, failure, message) ->
            // It writes only one error of a torrent into its log within a few seconds.
            val torrent = server.seed("Error in $folder".replace("/", ""), "Movie.mkv" to 3_000 * KB)
            val request = torrent.toRequest("error").also { it.folder = "$folder/x" }
            client.add(request)
            client.start(torrent.hash)
            val failed = server.load(client, request.tag) { it.state == ClientDownloadState.FAILED }
            failed.failure shouldBe failure
            failed.message.shouldNotBeNull() shouldContain message
            failed.folder shouldBe "$folder/x"
            client.list(onlyOwn = true).single().failure shouldBe failure
            client.remove(torrent.hash, withFiles = true)
            client.awaitGone(request.tag)
        }
    }

    test("a finished download that can't be moved is still in the folder for incomplete ones") {
        val torrent = server.seed("Unmoved", "Movie.mkv" to 100 * KB)
        val request = torrent.toRequest("unmoved").apply { folder = "/readonly/x" }
        client.add(request)
        client.start(torrent.hash)
        val done = server.load(client, request.tag)
        done.folder shouldBe "/downloads/temp"
        server.checkFiles(client, done, torrent)
    }

    test("qBittorrent's own limits only remove what the server doesn't look after") {
        server.admin.setPreferences {
            set(QBittorrentPrefs::maxRatioEnabled, true)
            set(QBittorrentPrefs::maxRatio, 0f)
            set(QBittorrentPrefs::maxRatioAction, MaxRatioAction.REMOVE_TORRENT_AND_FILES)
        }
        client.check().removesDownloads shouldBe true
        val managed = server.seed("Managed", "Movie.mkv" to 100 * KB)
        val other = server.seed("Other", "Movie.mkv" to 101 * KB)
        client.add(managed.toRequest("managed").apply { isManaged = true })
        client.add(other.toRequest("other"))
        server.admin.getTorrents().single { it.hash == managed.hash }.run {
            ratioLimit shouldBe ShareLimits.NO_RATIO_LIMIT
            seedingTimeLimit shouldBe -1
            inactiveSeedingTimeLimit shouldBe -1
        }
        listOf(managed, other).forEach { client.start(it.hash) }
        server.load(client, OWN + "managed")
        eventually(1.minutes, 3.seconds) {
            val left = client.find(tag = OWN + "other")
            if (left.any { !it.state.isComplete }) server.addPeer(other.hash)
            left.isEmpty()
        }
        // It checks all of them at once, every few seconds.
        client.watch(OWN + "managed", 12.seconds)
        val left = client.find(tag = OWN + "managed").single()
        left.state shouldBe ClientDownloadState.SEEDING
        server.checkFiles(client, left, managed)
    }

    test("ratio and time while it's shared") {
        val torrent = server.seed("Shared", "Movie.mkv" to 500 * KB)
        client.add(torrent.toRequest("shared"))
        client.start(torrent.hash)
        server.load(client, OWN + "shared") { it.state.isComplete && (it.seededSeconds ?: 0) > 1 }.ratio shouldBe 0.0
        server.connect(environment("SEEDER_URL")!!).use { seeder ->
            eventually {
                val shared = seeder.find(infoHashes = setOf(torrent.hash)).single()
                shared.state == ClientDownloadState.SEEDING && shared.ratio!! >= 0.9 && shared.seededSeconds!! > 0
            }
        }
    }

    test("the queue") {
        server.admin.setPreferences {
            set(QBittorrentPrefs::queueingEnabled, true)
            set(QBittorrentPrefs::maxActiveDownloads, 1)
            set(QBittorrentPrefs::dontCountSlowTorrents, false)
        }
        listOf("First", "Second").forEach { name ->
            val torrent = TestTorrent(name, listOf(TestTorrentFile("Movie.mkv", randomBytes(50 * KB, name.length))))
            client.add(torrent.toRequest(name))
            client.start(torrent.hash)
        }
        eventually {
            client.list(onlyOwn = true).map { it.state }.toSet() == setOf(ClientDownloadState.STALLED, ClientDownloadState.QUEUED)
        }
    }

    test("what qBittorrent refuses") {
        val broken = "d4:infod6:lengthi1e4:name1:a12:piece lengthi16384e6:pieces3:abcee".encodeToByteArray()
        val request = DownloadRequest(DownloadSource.ofTorrentFile(broken), OWN + "broken", "Broken")
        shouldThrow<DownloadClientException> { client.add(request) }.problem shouldBe DownloadClientProblem.INVALID_SOURCE
        client.find(infoHashes = setOf("1".repeat(40))).shouldBeEmpty()
        shouldThrow<DownloadClientException> { client.findFiles("1".repeat(40)) }.problem shouldBe DownloadClientProblem.NOT_FOUND
        client.remove("1".repeat(40), withFiles = true)
    }

    test("API keys") {
        val key = server.createApiKey()
        println("It has API keys: ${key != null}")
        listOfNotNull(key, "qbt_" + "a".repeat(28)).forEach { secret ->
            server.connect(username = null, password = secret).use { withKey ->
                if (secret == key) {
                    withKey.check().version shouldBe client.check().version
                    withKey.list(onlyOwn = true).shouldBeEmpty()
                } else {
                    repeat(3) { withKey.problem() shouldBe DownloadClientProblem.LOGIN_REFUSED }
                }
            }
        }
    }

    // The last one, since it also blocks the others.
    test("wrong passwords, and an address that is blocked for a while") {
        server.admin.setPreferences {
            set(QBittorrentPrefs::webUiMaxAuthFailCount, 3)
            set(QBittorrentPrefs::webUiBanDuration, 4)
        }
        val guard = LoginGuard(blockedFor = 5.seconds)
        server.connect(password = "wrong-password").use { wrong ->
            // Only the first one is sent.
            repeat(10) { wrong.problem() shouldBe DownloadClientProblem.LOGIN_REFUSED }
            server.connect(guard = guard).use { right ->
                right.list(onlyOwn = true)
                repeat(4) { shouldThrow<DownloadClientException> { wrong.check() }.problem shouldBe DownloadClientProblem.LOGIN_REFUSED }
                // Those that are signed in don't notice it.
                right.list(onlyOwn = true)
            }
        }
        val blocked = server.connect(guard = guard)
        shouldThrow<DownloadClientException> { blocked.list(onlyOwn = true) }.message shouldBe
            "qBittorrent blocks the server after too many wrong logins"
        shouldThrow<DownloadClientException> { blocked.list(onlyOwn = true) }.problem shouldBe DownloadClientProblem.LOGIN_REFUSED
        eventually { runCatching { blocked.list(onlyOwn = true) }.isSuccess }
        blocked.close()
    }
}

private const val OWN = "anystream-"

private suspend fun DownloadClient.problem(): DownloadClientProblem {
    val error = shouldThrow<DownloadClientException> { list(onlyOwn = true) }
    error.stackTraceToString() shouldNotContain "wrong-password"
    return error.problem
}

private suspend fun eventually(
    timeout: Duration = 20.seconds,
    interval: Duration = 100.milliseconds,
    condition: suspend () -> Boolean,
) {
    val isDone = withTimeoutOrNull(timeout) {
        while (!condition()) delay(interval)
        true
    }
    withClue("It took longer than $timeout") { isDone shouldBe true }
}

private suspend fun DownloadClient.await(
    tag: String,
    timeout: Duration = 30.seconds,
    interval: Duration = 100.milliseconds,
    condition: suspend (ClientDownload) -> Boolean,
): ClientDownload {
    var last: ClientDownload? = null
    withTimeoutOrNull(timeout) {
        while (true) {
            last = find(tag = tag).singleOrNull()
            if (last?.let { condition(it) } == true) break
            delay(interval)
        }
    }
    val found = withClue("The download with $tag") { last.shouldNotBeNull() }
    withClue("$tag is ${found.state} with ${found.leftBytes} of ${found.sizeBytes} bytes left, ${found.message}") {
        condition(found) shouldBe true
    }
    return found
}

/** While it starts again. */
private suspend fun DownloadClient.awaitAnswer(tag: String): ClientDownload {
    var found: ClientDownload? = null
    eventually {
        found = try {
            find(tag = tag).singleOrNull()
        } catch (e: DownloadClientException) {
            e.problem shouldBe DownloadClientProblem.UNREACHABLE
            null
        }
        found != null
    }
    return found!!
}

private suspend fun DownloadClient.awaitGone(
    tag: String,
    timeout: Duration = 20.seconds,
) = eventually(timeout) { find(tag = tag).isEmpty() }

private suspend fun DownloadClient.watch(
    tag: String,
    time: Duration,
): Set<ClientDownloadState> {
    val states = linkedSetOf<ClientDownloadState>()
    withTimeoutOrNull(time) {
        while (true) {
            states += find(tag = tag).map { it.state }
            delay(5.milliseconds)
        }
    }
    return states
}

private fun TestTorrent.toRequest(
    tag: String,
    isMagnet: Boolean = false,
): DownloadRequest {
    val source = if (isMagnet) DownloadSource.ofMagnetLink(magnetLink) else DownloadSource.ofTorrentFile(content)
    return DownloadRequest(source, OWN + tag, name).apply { waitsForStart = true }
}

/** The one that is tested, and another one that has all files. */
private class RealQBittorrent(
    private val url: String,
) : AutoCloseable {
    private val folder = Path(environment("FOLDER")!!)
    private val peer = environment("PEER")!!
    private val paths = PathMapper(listOf(PathMapping("/downloads", "$folder/client")))
    private val http = HttpClient(CIO)
    private val seeder = QBittorrentClient(environment("SEEDER_URL")!!, password = PASSWORD, httpClient = http)
    val admin = QBittorrentClient(url, password = PASSWORD, httpClient = http)

    fun connect(
        url: String = this.url,
        username: String? = "admin",
        password: String = PASSWORD,
        category: String = CATEGORY,
        guard: LoginGuard = LoginGuard(),
    ) = QBittorrentDownloadClient(DownloadClientConfig("real", "qBittorrent", url, username, password, category, null), http.engine, guard)

    suspend fun setUp() {
        // Every test removes all torrents with their files.
        withClue("This isn't a qBittorrent only for tests") { admin.getTorrents().shouldBeEmpty() }
        seeder.setPreferences { set(QBittorrentPrefs::queueingEnabled, false) }
        reset()
    }

    private suspend fun reset() {
        admin.setPreferences {
            set(QBittorrentPrefs::queueingEnabled, false)
            set(QBittorrentPrefs::tempPathEnabled, true)
            set(QBittorrentPrefs::incompleteFilesExt, false)
            set(QBittorrentPrefs::maxRatioEnabled, false)
            set(QBittorrentPrefs::maxRatioAction, MaxRatioAction.PAUSE_TORRENT)
        }
    }

    suspend fun removeAll() {
        val hashes = admin.getTorrents().map { it.hash }
        if (hashes.isNotEmpty()) admin.deleteTorrents(hashes, deleteFiles = true)
        reset()
    }

    /** Which comes with a newer library that isn't in all builds of the same version. */
    suspend fun knowsVersion2(): Boolean = admin.getBuildInfo().libtorrent.startsWith("2.")

    suspend fun createApiKey(): String? {
        // Requests of this client get the session.
        val answer = http.config { install(HttpCookies) }.use { client ->
            client.submitForm("$url/api/v2/auth/login", parametersOf("username" to listOf("admin"), "password" to listOf(PASSWORD)))
            client.post("$url/api/v2/app/rotateAPIKey")
        }
        if (answer.status == HttpStatusCode.NotFound) return null
        return Json
            .parseToJsonElement(answer.bodyAsText())
            .jsonObject
            .getValue("apiKey")
            .jsonPrimitive
            .content
    }

    suspend fun seed(
        name: String,
        vararg files: Pair<String, Int>,
        isPrivate: Boolean = false,
        isHybrid: Boolean = false,
    ): TestTorrent {
        val content = files.mapIndexed { index, (path, size) -> TestTorrentFile(path, randomBytes(size, seed = size + index)) }
        val torrent = TestTorrent(name, content, isPrivate, isHybrid)
        content.forEach { file ->
            folder
                .resolve("seeder/$name/${file.path}")
                .createParentDirectories()
                .writeBytes(file.content)
        }
        seeder.addTorrent {
            rawTorrents["$name.torrent"] = torrent.content
            savepath = "/downloads"
            useDownloadPath = false
            autoTMM = false
        }
        eventually {
            seeder.getTorrents().any { it.infohashV1 == torrent.hash && it.amountLeft == 0L && it.hasMetadata && it.progress == 1f }
        }
        return torrent
    }

    suspend fun addPeer(hash: String) = admin.addPeers(listOf(hash), listOf(peer))

    /** Waits for something that needs the other one. Connections can fail, and the next try takes long. */
    suspend fun load(
        client: DownloadClient,
        tag: String,
        interval: Duration = 100.milliseconds,
        condition: (ClientDownload) -> Boolean = { it.state.isComplete },
    ): ClientDownload {
        var time = TimeSource.Monotonic.markNow()
        addPeer(client.find(tag = tag).single().id)
        return client.await(tag, interval = interval) {
            if (time.elapsedNow() > 3.seconds) {
                time = TimeSource.Monotonic.markNow()
                addPeer(it.id)
            }
            condition(it)
        }
    }

    suspend fun restart() {
        val before = admin.getLogs().first().timestamp
        admin.shutdown()
        eventually(1.minutes) { runCatching { admin.getLogs().first().timestamp != before }.getOrDefault(false) }
    }

    fun pathOf(
        download: ClientDownload,
        path: String,
    ): Path = paths.toServer(download.folder!!, path).shouldNotBeNull()

    /** Everything that was wanted is there, is right and can be linked into a library. */
    suspend fun checkFiles(
        client: DownloadClient,
        download: ClientDownload,
        torrent: TestTorrent,
    ) {
        val library = folder.resolve("library").createDirectories()
        client.findFiles(download.id).filter { it.isWanted }.forEach { file ->
            file.leftBytes shouldBe 0
            val path = pathOf(download, file.path)
            // It can rename files with another ending a moment after it says that everything is complete.
            withClue(path) { eventually(5.seconds, 1.milliseconds) { path.exists() } }
            val content = torrent.files.single { "${torrent.name}/${it.path}" == file.path }.content
            withClue(path) { path.readBytes().contentEquals(content) shouldBe true }
            val link = Files.createLink(library.resolve("link").apply { deleteIfExists() }, path)
            Files.isSameFile(link, path) shouldBe true
            link.deleteIfExists()
        }
    }

    override fun close() {
        admin.close()
        seeder.close()
        http.close()
    }
}
