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
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.engine.mock.MockEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource

private const val HASH = "0123456789abcdef0123456789abcdef01234567"
private const val OTHER_HASH = "89abcdef0123456789abcdef0123456789abcdef"
private const val TAG = "anystream-1"
private val MAGNET = DownloadSource.ofMagnetLink("magnet:?xt=urn:btih:$HASH&tr=https://tracker.test/hidden-passkey")

private val TORRENT_FILE =
    "d8:announce20:https://tracker.test4:infod4:name9:Movie.mkv6:pieces20:${"a".repeat(20)}ee".encodeToByteArray()

private suspend fun problemOf(request: suspend () -> Unit): DownloadClientProblem {
    val error = shouldThrow<DownloadClientException> { request() }
    error.stackTraceToString() shouldNotContain "hidden"
    return error.problem
}

private fun Map<String, String>.toTorrent(hash: String = HASH) =
    FakeTorrent(hash, category = getValue("category"), tags = getValue("tags"), savePath = getValue("savepath"))

class QBittorrentDownloadClientTest :
    FunSpec({
        QBittorrentVersion.entries.forEach { version ->
            context("qBittorrent ${version.app}") {
                test("it's checked, and gets the category") {
                    val server = FakeQBittorrent(version)
                    val status = qBittorrentClient(server).check()
                    status.version shouldBe version.app.drop(1)
                    status.folder shouldBe "/downloads/anystream"
                    status.freeBytes shouldBe FREE_BYTES
                    status.categories shouldContainExactly listOf("anystream")
                    status.isCategoryMissing shouldBe false
                    status.removesDownloads shouldBe false
                    status.unpacks.shouldBeNull()
                    server.logins shouldBe 1
                }

                test("a magnet link is added once") {
                    val server = FakeQBittorrent(version)
                    server.createTorrent = { it.toTorrent() }
                    val client = qBittorrentClient(server)
                    val request = DownloadRequest(MAGNET, TAG, "Movie").apply { waitsForStart = true }
                    client.add(request) shouldBe HASH
                    client.add(request) shouldBe HASH

                    val form = server.changes.single { (path) -> path == "torrents/add" }.second
                    form["urls"] shouldBe MAGNET.magnetLink
                    form["category"] shouldBe "anystream"
                    form["tags"] shouldBe TAG
                    form["savepath"] shouldBe "/downloads/anystream"
                    form["autoTMM"] shouldBe "false"
                    form["stopCondition"] shouldBe "MetadataReceived"
                    form["stopped"] shouldBe "false"
                    // qBittorrent's own limits apply, as nobody else looks after it.
                    listOf("ratioLimit", "seedingTimeLimit", "inactiveSeedingTimeLimit", "shareLimitAction").forEach {
                        form[it].shouldBeNull()
                    }
                }

                test("qBittorrent never removes what the server looks after") {
                    val server = FakeQBittorrent(version)
                    server.createTorrent = { it.toTorrent() }
                    qBittorrentClient(server).add(DownloadRequest(MAGNET, TAG, "Movie").apply { isManaged = true })
                    val form = server.changes.single { (path) -> path == "torrents/add" }.second
                    form["ratioLimit"] shouldBe "-1.0"
                    form["seedingTimeLimit"] shouldBe "-1"
                    form["inactiveSeedingTimeLimit"] shouldBe "-1"
                    form["shareLimitAction"] shouldBe "Stop"
                }

                test("a refused login isn't tried again until it's checked") {
                    val server = FakeQBittorrent(version)
                    val client = qBittorrentClient(server, password = "hidden-wrong")
                    repeat(5) { problemOf { client.list(onlyOwn = true) } shouldBe DownloadClientProblem.LOGIN_REFUSED }
                    server.paths shouldContainExactly listOf("auth/login")

                    problemOf { client.check() } shouldBe DownloadClientProblem.LOGIN_REFUSED
                    server.logins shouldBe 2
                }

                test("a refused torrent isn't taken for an added one") {
                    val client = qBittorrentClient(FakeQBittorrent(version))
                    problemOf { client.add(DownloadRequest(MAGNET, TAG, "Movie")) } shouldBe DownloadClientProblem.REFUSED
                }
            }
        }

        test("the free space is always the present one") {
            val server = FakeQBittorrent(QBittorrentVersion.V5_2)
            val client = qBittorrentClient(server)
            client.check().freeBytes shouldBe FREE_BYTES
            server.freeBytes = 5
            client.check().freeBytes shouldBe 5
            client.findFreeBytes() shouldBe 5
        }

        test("requests that wait for a login don't repeat a refused one") {
            val server = FakeQBittorrent(QBittorrentVersion.V5_0).apply { loginTime = 50.milliseconds }
            val client = qBittorrentClient(server, password = "hidden-wrong")
            coroutineScope {
                List(5) { async(Dispatchers.Default) { problemOf { client.list(onlyOwn = true) } } }.awaitAll()
            } shouldBe List(5) { DownloadClientProblem.LOGIN_REFUSED }
            server.logins shouldBe 1

            val right = qBittorrentClient(server)
            coroutineScope { List(5) { async(Dispatchers.Default) { right.list(onlyOwn = true) } }.awaitAll() }
            server.logins shouldBe 2
        }

        test("a torrent file waits by itself") {
            val server = FakeQBittorrent(QBittorrentVersion.V5_2)
            val hash = findTorrentFileHashes(TORRENT_FILE).single()
            server.createTorrent = { it.toTorrent(hash) }
            val request = DownloadRequest(DownloadSource.ofTorrentFile(TORRENT_FILE), TAG, "Movie").apply {
                waitsForStart = true
                folder = "/other"
            }
            qBittorrentClient(server).add(request) shouldBe hash
            val form = server.changes.last().second
            form["file"] shouldBe "$TAG.torrent"
            form["stopped"] shouldBe "true"
            form["stopCondition"] shouldBe "None"
            form["savepath"] shouldBe "/other"
        }

        test("a torrent of somebody else is found by all of its hashes") {
            val server = FakeQBittorrent(QBittorrentVersion.V5_2)
            // A hybrid one, which qBittorrent knows by its newer hash.
            server.torrents += FakeTorrent(OTHER_HASH, infohashV1 = HASH, infohashV2 = OTHER_HASH + "0".repeat(24))
            val client = qBittorrentClient(server)
            shouldThrow<AlreadyAddedException> { client.add(DownloadRequest(MAGNET, TAG, "Movie")) }.id shouldBe OTHER_HASH
            server.changes.shouldBeEmpty()

            val found = client.find(infoHashes = setOf(HASH.uppercase())).single()
            found.infoHashes shouldBe setOf(HASH, OTHER_HASH)
            found.isOwn shouldBe false
        }

        test("a torrent is found by its tag when its category and hash have changed") {
            val server = FakeQBittorrent(QBittorrentVersion.V5_3)
            server.torrents += FakeTorrent(OTHER_HASH, category = "movies", tags = "mine, $TAG")
            server.torrents += FakeTorrent(HASH, category = "anystream")
            val client = qBittorrentClient(server)
            client.list(onlyOwn = true).map { it.id } shouldContainExactly listOf(HASH)
            client.list(onlyOwn = false).size shouldBe 2
            val found = client.find(tag = TAG).single()
            found.id shouldBe OTHER_HASH
            found.tags shouldBe setOf("mine", TAG)
            client.find().shouldBeEmpty()
        }

        test("the states of torrents") {
            val server = FakeQBittorrent(QBittorrentVersion.V5_2)
            val client = qBittorrentClient(server)

            suspend fun stateOf(
                state: String,
                left: Long = 0,
            ): ClientDownloadState {
                server.torrents.clear()
                server.torrents += FakeTorrent(HASH, state, category = "anystream", left = left)
                return client.list(onlyOwn = true).single().state
            }
            stateOf("metaDL") shouldBe ClientDownloadState.LOADING_METADATA
            stateOf("stoppedDL", left = 1_000) shouldBe ClientDownloadState.WAITING_FOR_START
            stateOf("stoppedDL", left = 10) shouldBe ClientDownloadState.PAUSED
            stateOf("stalledDL", left = 10) shouldBe ClientDownloadState.STALLED
            // The check can still fail.
            stateOf("checkingUP") shouldBe ClientDownloadState.CHECKING
            stateOf("moving") shouldBe ClientDownloadState.MOVING
            stateOf("stalledUP") shouldBe ClientDownloadState.SEEDING
            stateOf("stoppedUP") shouldBe ClientDownloadState.FINISHED
            stateOf("missingFiles") shouldBe ClientDownloadState.FILES_MISSING
            stateOf("somethingNew") shouldBe ClientDownloadState.UNKNOWN

            // What it says about a new magnet link.
            listOf("queuedDL", "stalledDL", "checkingResumeData").forEach { state ->
                server.torrents.clear()
                server.torrents += FakeTorrent(HASH, state, size = 0, left = 0, hasMetadata = false)
                val torrent = client.list(onlyOwn = false).single()
                torrent.state shouldBe ClientDownloadState.LOADING_METADATA
                torrent.isPrivate.shouldBeNull()
            }
        }

        test("the folder is where the files really are") {
            val server = FakeQBittorrent(QBittorrentVersion.V5_3)
            val client = qBittorrentClient(server)

            suspend fun folderOf(
                state: String,
                actual: String,
                downloadPath: String = "/downloads/temp",
                savePath: String = "/downloads",
                hasMetadata: Boolean = true,
            ): String? {
                server.torrents.clear()
                server.torrents += FakeTorrent(
                    HASH,
                    state,
                    savePath = savePath,
                    downloadPath = downloadPath,
                    folder = actual,
                    hasMetadata = hasMetadata,
                )
                return client.list(onlyOwn = false).single().folder
            }
            folderOf("metaDL", actual = "", hasMetadata = false) shouldBe "/downloads/temp"
            folderOf("downloading", actual = "/downloads/temp") shouldBe "/downloads/temp"
            folderOf("downloading", actual = "/downloads", downloadPath = "") shouldBe "/downloads"
            folderOf("stalledUP", actual = "/downloads") shouldBe "/downloads"
            // The other folder is full or can't be written.
            folderOf("stalledUP", actual = "/downloads/temp") shouldBe "/downloads/temp"
            // It was complete before.
            folderOf("checkingUP", actual = "/movies", savePath = "/movies") shouldBe "/movies"
            folderOf("missingFiles", actual = "/movies", savePath = "/movies") shouldBe "/movies"
            folderOf("stalledUP", actual = "/downloads/temporary", savePath = "/downloads/temporary") shouldBe "/downloads/temporary"
        }

        test("the reason of a failure comes from the log") {
            val server = FakeQBittorrent(QBittorrentVersion.V5_2)
            val client = qBittorrentClient(server)

            fun warn(
                name: String,
                reason: String,
                folder: String = "/downloads",
            ) {
                server.warnings +=
                    """File error alert. Torrent: "$name". File: "$folder/$name/Movie.mkv". Reason: "$name file_write ($folder/$name/Movie.mkv) error: $reason""""
            }
            val torrent = FakeTorrent(HASH, "error", left = 10, category = "anystream")
            server.torrents += torrent
            warn("Movie", "Read-only file system")
            warn("Movie", "No space left on device")
            warn("Another Movie", "Permission denied")
            warn("Movie", "Permission denied", folder = "/before")
            repeat(3) {
                val failed = client.list(onlyOwn = true).single()
                failed.failure shouldBe ClientDownloadFailure.DISK_FULL
                failed.message shouldBe "Movie file_write (/downloads/Movie/Movie.mkv) error: No space left on device"
            }
            server.paths.count { it == "log/main" } shouldBe 1

            // It fails again after somebody started it.
            torrent.state = "downloading"
            client
                .find(tag = "", ids = setOf(HASH))
                .single()
                .message
                .shouldBeNull()
            torrent.state = "error"
            warn("Movie", "Permission denied")
            client.list(onlyOwn = true).single().failure shouldBe ClientDownloadFailure.NO_ACCESS

            torrent.name = "Unknown"
            client.resume(HASH)
            val unknown = client.list(onlyOwn = true).single()
            unknown.failure shouldBe ClientDownloadFailure.OTHER
            unknown.message.shouldBeNull()
        }

        test("a category below its own one is somebody else's") {
            val server = FakeQBittorrent(QBittorrentVersion.V5_2)
            server.torrents += FakeTorrent(HASH, category = "anystream/other")
            val client = qBittorrentClient(server)
            client.list(onlyOwn = true).shouldBeEmpty()
            client.list(onlyOwn = false).single().isOwn shouldBe false
        }

        test("a hybrid torrent is still known by its old hash") {
            val server = FakeQBittorrent(QBittorrentVersion.V5_3)
            server.torrents += FakeTorrent(OTHER_HASH, infohashV1 = HASH, infohashV2 = OTHER_HASH + "0".repeat(24), tags = "mine, $TAG")
            val client = qBittorrentClient(server)
            client.findFiles(HASH).size shouldBe 2
            problemOf { client.findFiles("1".repeat(40)) } shouldBe DownloadClientProblem.NOT_FOUND
            client.start(HASH)
            client.remove(HASH, withFiles = true)
            server.changes shouldContainExactly listOf(
                "torrents/start" to mapOf("hashes" to OTHER_HASH),
                "torrents/delete" to mapOf("hashes" to OTHER_HASH, "deleteFiles" to "true"),
                // Tags of people stay.
                "torrents/deleteTags" to mapOf("tags" to TAG),
            )

            // One that a person also uses for others stays with them.
            server.changes.clear()
            server.torrents += listOf(FakeTorrent(HASH, tags = TAG), FakeTorrent(OTHER_HASH, tags = TAG))
            client.remove(HASH, withFiles = false)
            server.changes.map { it.first } shouldContainExactly listOf("torrents/delete")
        }

        test("the details of a torrent") {
            val server = FakeQBittorrent(QBittorrentVersion.V5_2)
            server.torrents += FakeTorrent(HASH, "error", left = 10)
            server.warnings +=
                """File error alert. Torrent: "Movie". File: "/downloads/Movie/Movie.mkv". Reason: "No space left on device, https://tracker.test/hidden-passkey""""
            val client = qBittorrentClient(server)
            val torrent = client.list(onlyOwn = false).single()
            torrent.failure shouldBe ClientDownloadFailure.DISK_FULL
            torrent.message shouldBe "No space left on device, ***"
            torrent.leftBytes shouldBe 10
            torrent.secondsLeft.shouldBeNull()
            torrent.seeders shouldBe 7
            torrent.ratio shouldBe 1.5
            torrent.isPrivate shouldBe true

            val (video, text) = client.findFiles(HASH)
            video.path shouldBe "Movie/Movie.mkv"
            video.leftBytes shouldBe 450
            video.isWanted shouldBe true
            text.isWanted shouldBe false
        }

        test("only known torrents are changed") {
            val server = FakeQBittorrent(QBittorrentVersion.V5_2)
            server.torrents += FakeTorrent(HASH)
            val client = qBittorrentClient(server)
            // qBittorrent takes this for every torrent.
            problemOf { client.pause("all") } shouldBe DownloadClientProblem.NOT_FOUND
            problemOf { client.resume(OTHER_HASH) } shouldBe DownloadClientProblem.NOT_FOUND
            client.remove("all", withFiles = true)
            client.remove(OTHER_HASH, withFiles = true)
            server.changes.shouldBeEmpty()

            client.start(HASH, skippedFiles = setOf(3, 1))
            client.remove(HASH, withFiles = false)
            server.changes shouldContainExactly listOf(
                "torrents/filePrio" to mapOf("hash" to HASH, "id" to "1|3", "priority" to "0"),
                "torrents/start" to mapOf("hashes" to HASH),
                "torrents/delete" to mapOf("hashes" to HASH, "deleteFiles" to "false"),
            )
        }

        test("a session that has ended is renewed") {
            val server = FakeQBittorrent(QBittorrentVersion.V5_2)
            val client = qBittorrentClient(server)
            client.list(onlyOwn = true)
            server.endSession()
            client.list(onlyOwn = true).shouldBeEmpty()
            server.logins shouldBe 2
        }

        test("a blocked address is tried again after a while") {
            val time = TestTimeSource()
            val server = FakeQBittorrent(QBittorrentVersion.V5_0)
            server.isBlocked = true
            val client = qBittorrentClient(server, guard = LoginGuard(blockedFor = 10.minutes, time = time))
            repeat(3) { problemOf { client.list(onlyOwn = true) } shouldBe DownloadClientProblem.LOGIN_REFUSED }
            server.logins shouldBe 1

            server.isBlocked = false
            time += 11.minutes
            client.list(onlyOwn = true).shouldBeEmpty()
        }

        test("API keys") {
            val server = FakeQBittorrent(QBittorrentVersion.V5_2)
            qBittorrentClient(server, password = QBITTORRENT_KEY, username = null).check().version shouldBe "5.2.4"
            val wrong = qBittorrentClient(server, password = "hidden-wrong", username = null)
            repeat(3) { problemOf { wrong.list(onlyOwn = true) } shouldBe DownloadClientProblem.LOGIN_REFUSED }
            server.logins shouldBe 0
        }

        test("no password is needed when qBittorrent doesn't ask for one") {
            val server = FakeQBittorrent(QBittorrentVersion.V5_0, hasPassword = false)
            qBittorrentClient(server, password = null, username = null).list(onlyOwn = false).shouldBeEmpty()
        }

        test("settings that remove torrents are found") {
            val server = FakeQBittorrent(QBittorrentVersion.V5_0)
            val client = qBittorrentClient(server, folder = "/data")
            server.maxRatioAction = 3
            val status = client.check()
            status.removesDownloads shouldBe true
            status.folder shouldBe "/data"
            server.categories["anystream"] shouldBe "/data"
        }

        test("what else can go wrong") {
            val old = FakeQBittorrent(QBittorrentVersion.V5_0).apply { apiVersion = "2.9.3" }
            problemOf { qBittorrentClient(old).check() } shouldBe DownloadClientProblem.VERSION_TOO_OLD

            val broken = FakeQBittorrent(QBittorrentVersion.V5_0)
            val client = qBittorrentClient(broken)
            client.list(onlyOwn = true)
            broken.broken = """[{"magnet_uri":"magnet:?tr=https://tracker.test/hidden-passkey"}]"""
            problemOf { client.list(onlyOwn = true) } shouldBe DownloadClientProblem.UNEXPECTED_ANSWER

            val config = DownloadClientConfig("id", "name", "http://qbittorrent.test", "admin", "hidden", "anystream", null)
            val gone = QBittorrentDownloadClient(config, MockEngine { throw IOException("hidden") })
            problemOf { gone.list(onlyOwn = true) } shouldBe DownloadClientProblem.UNREACHABLE

            val server = FakeQBittorrent(QBittorrentVersion.V5_0)
            val sources = listOf(
                DownloadSource.ofMagnetLink("https://example.test/hidden") to DownloadClientProblem.INVALID_SOURCE,
                DownloadSource.ofTorrentFile("<html>hidden</html>".encodeToByteArray()) to DownloadClientProblem.INVALID_SOURCE,
                DownloadSource.ofNzbLink("https://example.test/hidden") to DownloadClientProblem.NOT_SUPPORTED,
            )
            sources.forEach { (source, problem) ->
                problemOf { qBittorrentClient(server).add(DownloadRequest(source, TAG, "Movie")) } shouldBe problem
            }
            server.paths.shouldBeEmpty()
        }
    })
