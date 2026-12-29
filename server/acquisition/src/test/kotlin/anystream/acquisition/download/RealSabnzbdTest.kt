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
import anystream.models.DownloadClientId
import anystream.models.DownloadClientRow
import anystream.models.DownloadClientType
import anystream.models.DownloadProtocol
import anystream.models.api.PathMapping
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.annotation.EnabledCondition
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.Spec
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.longs.shouldBeGreaterThan
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.engine.cio.CIO
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Path
import java.util.UUID
import kotlin.io.path.Path
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.random.Random
import kotlin.reflect.KClass
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val ADDRESS = "ANYSTREAM_TEST_SABNZBD"
private const val KEY = "ANYSTREAM_TEST_SABNZBD_KEY"
private const val FOLDER = "ANYSTREAM_TEST_SABNZBD_FOLDER"
private const val NEWS_HOST = "ANYSTREAM_TEST_SABNZBD_NEWS_HOST"

private fun env(name: String): String? = System.getenv(name)?.ifBlank { null }

internal class HasRealSabnzbd : EnabledCondition {
    override fun evaluate(kclass: KClass<out Spec>): Boolean = env(ADDRESS) != null && env(KEY) != null && env(FOLDER) != null
}

/**
 * Compares [SabnzbdDownloadClient] with a real SABnzbd. It only runs with these variables:
 *
 * - ANYSTREAM_TEST_SABNZBD: its address, with an IP address or localhost
 * - ANYSTREAM_TEST_SABNZBD_KEY: its API key, which it writes to sabnzbd.ini
 * - ANYSTREAM_TEST_SABNZBD_FOLDER: the folder on this computer that SABnzbd has as /data
 * - ANYSTREAM_TEST_SABNZBD_NEWS_HOST: the name of this computer for SABnzbd, "host.docker.internal" by default
 *
 * Take one that has nothing else to do, as this changes its settings and removes all its downloads:
 *
 *     docker run -d --name sabnzbd-test --dns 127.0.0.1 --add-host host.docker.internal:host-gateway \
 *       -e PUID=$(id -u) -e PGID=$(id -g) -p 127.0.0.1:28085:8080 -v $PWD/config:/config -v $PWD/data:/data \
 *       lscr.io/linuxserver/sabnzbd:5.2.0
 *
 * The news server of the tests only listens on the loopback address. Docker Desktop reaches it from containers.
 */
@EnabledIf(HasRealSabnzbd::class)
class RealSabnzbdTest :
    FunSpec({
        val address = env(ADDRESS).orEmpty()
        val key = env(KEY).orEmpty()
        val data = Path(env(FOLDER).orEmpty())
        val host = env(NEWS_HOST) ?: "host.docker.internal"
        val news = NewsServer()
        val engine = CIO.create()
        val api = SabnzbdApi(engine, address, key)

        fun client(
            key: String? = env(KEY),
            category: String = "AnyStream",
        ) = SabnzbdDownloadClient(DownloadClientConfig("id", "SABnzbd", address, null, key, category, null), engine)

        val client = client()
        val paths = PathMapper(listOf(PathMapping("/data", data.toString())))
        val connected = ConnectedDownloadClient(
            DownloadClientRow(
                id = DownloadClientId("id"),
                type = DownloadClientType.SABNZBD,
                protocol = DownloadProtocol.USENET,
                name = "SABnzbd",
                isEnabled = true,
                url = address,
                username = null,
                secret = null,
                category = "AnyStream",
                folder = null,
                pathMappings = "[]",
                ratioGoal = null,
                seedMinutesGoal = null,
                seeds = true,
                seedsPrivate = true,
                metadataLimitMinutes = 30.0,
                startLimitMinutes = 360.0,
                stalledLimitMinutes = 1440.0,
                removesFinished = true,
                createdAt = Clock.System.now(),
            ),
            client,
            paths,
            { emptyList() },
        )

        fun newTag() = "anystream-${UUID.randomUUID()}"

        suspend fun setting(
            name: String,
            value: String,
        ) = api.get("set_config", "section" to "misc", "keyword" to name, "value" to value)

        fun request(
            files: List<PostedFile>,
            name: String = "Movie",
            tag: String = newTag(),
        ) = DownloadRequest(DownloadSource.ofNzbFile(news.post(files)), tag, name)

        suspend fun find(id: String): ClientDownload = client.find(ids = setOf(id)).single()

        suspend fun waitFor(
            id: String,
            vararg states: ClientDownloadState,
        ): ClientDownload {
            repeat(1_200) {
                val download = find(id)
                if (download.state in states) return download
                if (download.state == ClientDownloadState.FAILED) error("It failed: ${download.message}")
                delay(50.milliseconds)
            }
            error("It is ${find(id).state}, not ${states.toList()}")
        }

        suspend fun finish(request: DownloadRequest): ClientDownload = waitFor(client.add(request), ClientDownloadState.FINISHED)

        suspend fun fail(request: DownloadRequest): ClientDownload = waitFor(client.add(request), ClientDownloadState.FAILED)

        fun ClientDownload.serverFolder(): Path = paths.toServer(folder.shouldNotBeNull()).shouldNotBeNull()

        /** All folders of jobs, whether they are finished or not. */
        fun findFolders(tag: String): List<Path> =
            listOf(data.resolve("complete/AnyStream"), data.resolve("incomplete"))
                .filter { it.exists() }
                .flatMap { it.listDirectoryEntries() }
                .filter { tag in it.name }

        suspend fun clear() {
            client.list(onlyOwn = true).forEach { connected.remove(it.id, withFiles = true) }
        }

        fun random(megabytes: Int) = Random.nextBytes(megabytes * 1_000_000)

        beforeSpec {
            listOf("download_dir" to "/data/incomplete", "complete_dir" to "/data/complete").forEach { (name, folder) ->
                setting(name, folder)
            }
            // It waits after a problem with the news server.
            listOf("no_penalties" to "1", "history_retention_option" to "all", "pause_on_pwrar" to "1").forEach { (name, value) ->
                setting(name, value)
            }
            api.get(
                "set_config",
                "section" to "servers",
                "name" to "anystream-test",
                "host" to host,
                "port" to "${news.port}",
                "connections" to "4",
                "ssl" to "0",
                "enable" to "1",
            )
            clear()
        }

        beforeTest {
            news.delayMillis = 0
            news.isAway = false
            news.linkDelayMillis = 0
            api.get("resume_pp")
        }

        afterSpec {
            clear()
            api.get("del_config", "section" to "servers", "keyword" to "anystream-test")
            client.close()
            engine.close()
            news.close()
        }

        test("check and the keys") {
            val status = client.check()
            println("SABnzbd ${status.version}")
            status.folder shouldBe "/data/complete/AnyStream"
            status.freeBytes.shouldNotBeNull() shouldBeGreaterThan 0
            status.isCategoryMissing shouldBe false
            status.removesDownloads shouldBe false
            // It's changed to lower case.
            status.categories shouldContain "anystream"

            suspend fun problem(key: String?) = shouldThrow<DownloadClientException> { client(key).check() }.problem
            problem("0123456789abcdef0123456789abcdef") shouldBe DownloadClientProblem.LOGIN_REFUSED
            problem(null) shouldBe DownloadClientProblem.LOGIN_REFUSED
            val misc = api.get("get_config", "section" to "misc", "keyword" to "nzb_key").child("config")?.child("misc")
            problem(misc?.text("nzb_key")) shouldBe DownloadClientProblem.KEY_TOO_LIMITED
        }

        test("a file that waits for its start") {
            val content = random(3)
            val request =
                request(listOf(PostedFile("abc123.mkv", content), PostedFile("abc123.nfo", ByteArray(100) { 65 })), "Some.Movie.2019")
            request.waitsForStart = true
            val id = client.add(request)
            // Also when the server has forgotten that it was added.
            client.add(request) shouldBe id
            client().find(tag = request.tag).map { it.id } shouldContainExactly listOf(id)

            find(id).run {
                state shouldBe ClientDownloadState.WAITING_FOR_START
                name shouldBe "Some.Movie.2019"
                tags shouldBe setOf(request.tag)
                isOwn shouldBe true
                folder.shouldBeNull()
            }
            client.findFiles(id).map { it.path }.toSet() shouldBe setOf("abc123.mkv", "abc123.nfo")
            client.start(id)
            val download = waitFor(id, ClientDownloadState.FINISHED)
            download.isFolderExclusive.shouldBeTrue()
            download.leftBytes shouldBe 0
            download.serverFolder().listDirectoryEntries().maxOf { it.fileSize() } shouldBe content.size.toLong()
            client.list(onlyOwn = true).map { it.id } shouldContain id
        }

        test("only the folder of the job is deleted") {
            val archive = PostedFile("abc.rar", rarOf(mapOf("Movie/movie.mkv" to random(2), "Movie/movie.nfo" to random(1))))
            val downloads = listOf(
                // A file on its own.
                finish(request(listOf(PostedFile("movie.mkv", random(2))))),
                finish(request(listOf(PostedFile("one.mkv", random(2)), PostedFile("two.mkv", random(2))))),
                finish(request(listOf(archive))),
                // Another one with the same files.
                finish(request(listOf(archive))),
            )
            val folders = downloads.map { it.serverFolder() }
            folders.distinct().size shouldBe downloads.size
            downloads.forEachIndexed { index, download ->
                folders[index].parent shouldBe data.resolve("complete/AnyStream")
                connected.remove(download.id, withFiles = true)
                folders.map { it.exists() } shouldBe folders.indices.map { it > index }
                client.find(ids = setOf(download.id)).shouldBeEmpty()
            }
        }

        test("nothing is deleted when others can be in the same folder") {
            // Without folders for jobs.
            api.get("set_config", "section" to "categories", "name" to "shared", "dir" to "shared*")
            val shared = client(category = "shared")
            val connectedShared = ConnectedDownloadClient(connected.settings, shared, paths, { emptyList() })
            val downloads = listOf(
                listOf(PostedFile("movie.mkv", random(1))),
                listOf(PostedFile("one.mkv", random(1)), PostedFile("two.mkv", random(1))),
            ).map { files ->
                val id = shared.add(request(files))
                waitFor(id, ClientDownloadState.FINISHED)
            }
            val files = data.resolve("complete/shared").listDirectoryEntries().toSet()
            downloads.forEach { download ->
                download.isFolderExclusive shouldBe false
                shouldThrow<DownloadClientException> { connectedShared.remove(download.id, withFiles = true) }.problem shouldBe
                    DownloadClientProblem.FILES_NOT_DELETED
                connectedShared.remove(download.id, withFiles = false)
            }
            data.resolve("complete/shared").listDirectoryEntries().toSet() shouldBe files
            files.forEach { it.deleteExisting() }
        }

        test("a job of a person with the name of a folder above it") {
            val own = finish(request(listOf(PostedFile("movie.mkv", random(1)))))
            listOf("complete", "AnyStream").forEach { name ->
                val nzb = news.post(listOf(PostedFile("one.mkv", random(1)), PostedFile("two.mkv", random(1))))
                val answer = api.upload(nzb, "$name.nzb", listOf("cat" to "AnyStream", "nzbname" to name))
                val id = checkNotNull(answer["nzo_ids"])
                    .jsonArray
                    .single()
                    .jsonPrimitive.content
                val folder = waitFor(id, ClientDownloadState.FINISHED).run {
                    println("$name is in ${this.folder}, exclusive: $isFolderExclusive")
                    data.resolve("complete/AnyStream/$name")
                }
                folder.exists().shouldBeTrue()
                val isDeleted = runCatching { connected.remove(id, withFiles = true) }.isSuccess
                folder.exists() shouldBe !isDeleted
                own
                    .serverFolder()
                    .listDirectoryEntries()
                    .single()
                    .fileSize() shouldBe 1_000_000
                if (!isDeleted) {
                    connected.remove(id, withFiles = false)
                    folder.toFile().deleteRecursively()
                }
            }
            connected.remove(own.id, withFiles = true)
        }

        test("only the entry is removed without the files") {
            val download = finish(request(listOf(PostedFile("movie.mkv", random(1)))))
            connected.remove(download.id, withFiles = false)
            client.find(ids = setOf(download.id)).shouldBeEmpty()
            download.serverFolder().toFile().run {
                exists().shouldBeTrue()
                deleteRecursively()
            }
        }

        test("names are found again") {
            listOf(
                "Ä".repeat(300),
                "\uD83C\uDFAC".repeat(100),
                "a".repeat(300),
                "Am\u00E9lie: \"One\" / Two? {word} [2001] <x> | * \\ 100% & more...",
                "name / password",
                "..",
            ).forEach { name ->
                val request = request(listOf(PostedFile("movie.mkv", random(1))), name)
                val download = finish(request)
                client().find(tag = request.tag).single().id shouldBe download.id
                download.isFolderExclusive.shouldBeTrue()
                download.serverFolder().exists().shouldBeTrue()
                connected.remove(download.id, withFiles = true)
                findFolders(request.tag).shouldBeEmpty()
            }
        }

        test("an NZB file by its address") {
            news.linkDelayMillis = 1_500
            val nzb = news.post(listOf(PostedFile("movie.mkv", random(1))))
            val link = "http://$host:${news.link("movie", nzb)}?apikey=hidden-indexer-key"
            // Both are changed while it's still loaded.
            val started = DownloadRequest(DownloadSource.ofNzbLink(link), newTag(), "Movie").apply { waitsForStart = true }
            val paused = DownloadRequest(DownloadSource.ofNzbLink(link), newTag(), "Movie")
            val startedId = client.add(started)
            val pausedId = client.add(paused)
            find(startedId).run {
                state shouldBe ClientDownloadState.LOADING_METADATA
                name shouldBe "Movie"
            }
            val removed = DownloadRequest(DownloadSource.ofNzbLink(link), newTag(), "Movie")
            connected.remove(client.add(removed), withFiles = true)
            client.start(startedId)
            client.pause(pausedId)
            waitFor(startedId, ClientDownloadState.FINISHED)
            waitFor(pausedId, ClientDownloadState.WAITING_FOR_START, ClientDownloadState.PAUSED)
            client.resume(pausedId)
            waitFor(pausedId, ClientDownloadState.FINISHED)
            client.find(tag = removed.tag).shouldBeEmpty()
        }

        test("removing while its NZB file is fetched") {
            val nzb = news.post(listOf(PostedFile("movie.mkv", random(1))))
            val link = "http://$host:${news.link("fetched", nzb)}"

            suspend fun addFetched(delayMillis: Long): Pair<String, String> {
                news.linkDelayMillis = delayMillis
                val before = news.linkRequests.get()
                val request = DownloadRequest(DownloadSource.ofNzbLink(link), newTag(), "Movie")
                val id = client.add(request)
                eventually(10.seconds) { news.linkRequests.get() shouldBeGreaterThan before }
                return id to request.tag
            }
            // SABnzbd alone adds it nevertheless.
            val (plainId, plainTag) = addFetched(2_000)
            api.get("queue", "name" to "delete", "value" to plainId, "del_files" to "1")
            client().find(tag = plainTag).shouldBeEmpty()
            eventually(10.seconds) { client().find(tag = plainTag).single().id shouldBe plainId }

            val (id, tag) = addFetched(2_000)
            connected.remove(id, withFiles = true)
            delay(3.seconds)
            client().find(tag = tag).shouldBeEmpty()
            findFolders(tag).shouldBeEmpty()

            // It isn't looked for that long, but doesn't load anything then.
            val (lateId, lateTag) = addFetched(9_000)
            connected.remove(lateId, withFiles = true)
            eventually(15.seconds) { client().find(tag = lateTag).single().state shouldBe ClientDownloadState.WAITING_FOR_START }
            connected.remove(lateId, withFiles = true)
            client().find(tag = lateTag).shouldBeEmpty()
        }

        test("an address without an NZB file") {
            val link = "http://$host:${news.link("missing", null)}?apikey=hidden-indexer-key"
            val request = DownloadRequest(DownloadSource.ofNzbLink(link), newTag(), "Movie")
            val download = fail(request)
            download.name shouldBe "Movie"
            download.folder.shouldBeNull()
            download.message.orEmpty() shouldNotContain "hidden"
            client().find(tag = request.tag).single().state shouldBe ClientDownloadState.FAILED
            connected.remove(download.id, withFiles = true)
            client.find(ids = setOf(download.id)).shouldBeEmpty()
        }

        test("damaged downloads") {
            val content = random(20)
            val file = PostedFile("movie.mkv", content, missingParts = setOf(5))
            val repaired = finish(request(listOf(file) + parityOf(file.name, content)))
            repaired
                .serverFolder()
                .listDirectoryEntries("*.mkv")
                .single()
                .toFile()
                .readBytes()
                .contentEquals(content)
                .shouldBeTrue()

            val broken = PostedFile("movie.mkv", content, missingParts = setOf(5, 15, 25))
            val rar = rarOf(mapOf("movie.mkv" to content))
            listOf(
                listOf(broken) + parityOf(file.name, content),
                listOf(PostedFile("movie.mkv", content, missingParts = (1..40).toSet())),
                listOf(PostedFile("movie.rar", rar, missingParts = setOf(5))),
            ).forEach { files ->
                val request = request(files)
                val download = fail(request)
                download.failure shouldBe ClientDownloadFailure.INCOMPLETE
                connected.remove(download.id, withFiles = true)
                findFolders(request.tag).shouldBeEmpty()
            }
        }

        test("an archive with a password") {
            val rar = rarOf(mapOf("movie.mkv" to random(20)), isEncrypted = true)
            news.delayMillis = 100
            val request = request(listOf(PostedFile("movie.rar", rar), PostedFile("other.bin", random(20))))
            val download = fail(request)
            download.failure shouldBe ClientDownloadFailure.NEEDS_PASSWORD
            connected.remove(download.id, withFiles = true)
            findFolders(request.tag).shouldBeEmpty()
        }

        test("failures in another language") {
            setting("language", "de")
            try {
                val translated = client()
                val id = client.add(
                    request(listOf(PostedFile("movie.rar", rarOf(mapOf("movie.mkv" to random(20))), missingParts = setOf(5)))),
                )
                waitFor(id, ClientDownloadState.FAILED)
                translated.find(ids = setOf(id)).single().run {
                    println("In German: $message")
                    failure shouldBe ClientDownloadFailure.INCOMPLETE
                }
            } finally {
                setting("language", "en")
            }
        }

        test("pausing and removing while it's downloaded") {
            news.delayMillis = 200
            val request = request(listOf(PostedFile("movie.rar", rarOf(mapOf("movie.mkv" to random(40))))))
            val next = request(listOf(PostedFile("movie.mkv", random(1))))
            val id = client.add(request)
            val nextId = client.add(next)
            waitFor(id, ClientDownloadState.DOWNLOADING)
            find(nextId).state shouldBe ClientDownloadState.QUEUED
            eventually(20.seconds) { find(id).run { leftBytes shouldBeLessThan sizeBytes } }

            client.pause(id)
            find(id).state shouldBe ClientDownloadState.PAUSED
            client.resume(id)
            find(id).state shouldBe ClientDownloadState.DOWNLOADING
            connected.remove(id, withFiles = true)
            client.find(tag = request.tag).shouldBeEmpty()
            eventually(5.seconds) { findFolders(request.tag).shouldBeEmpty() }
            waitFor(nextId, ClientDownloadState.FINISHED)
        }

        test("which job should be loading") {
            news.delayMillis = 500
            val ids = List(2) { client.add(request(listOf(PostedFile("movie$it.mkv", random(30))))) }
            waitFor(ids[0], ClientDownloadState.DOWNLOADING)
            client.findCurrent(ids.toSet()) shouldBe ids[0]
            client.findCurrent(setOf(ids[1])).shouldBeNull()
            api.get("pause")
            client.findCurrent(ids.toSet()).shouldBeNull()
            api.get("resume")
            client.pause(ids[0])
            client.findCurrent(ids.toSet()) shouldBe ids[1]
            client.resume(ids[0])
            client.findCurrent(ids.toSet()) shouldBe ids[0]

            news.isAway = true
            eventually(60.seconds) { client.findCurrent(ids.toSet()).shouldBeNull() }
            repeat(20) {
                client.findCurrent(ids.toSet()).shouldBeNull()
                delay(500.milliseconds)
            }
            find(ids[0]).state shouldBe ClientDownloadState.DOWNLOADING
            news.isAway = false
            news.delayMillis = 0
            ids.forEach { waitFor(it, ClientDownloadState.FINISHED) }
        }

        test("removing while it's processed") {
            val content = random(60)
            val damaged = PostedFile("movie.mkv", content, missingParts = setOf(5))

            suspend fun addProcessed(): DownloadRequest {
                api.get("pause_pp")
                val request = request(listOf(damaged) + parityOf(damaged.name, content))
                val id = client.add(request)
                eventually(30.seconds) { find(id).state shouldBe ClientDownloadState.VERIFYING }
                return request
            }
            // The first one waits behind nothing, the others behind it.
            val requests = List(3) { addProcessed() }
            val ids = requests.map { client.find(tag = it.tag).single().id }
            ids.map { find(it).isQueued } shouldBe List(3) { true }
            connected.remove(ids[2], withFiles = true)
            findFolders(requests[2].tag).shouldBeEmpty()

            api.get("resume_pp")
            eventually(10.seconds) {
                val slots = api
                    .get("history", "nzo_ids" to ids[0])
                    .child("history")
                    ?.children("slots")
                    .orEmpty()
                slots.single().status shouldBe "Repairing"
            }
            ids.take(2).map { find(it).isQueued } shouldBe listOf(false, true)
            eventually(10.seconds) { find(ids[0]).message.orEmpty() shouldContain "%" }
            connected.remove(ids[0], withFiles = true)
            findFolders(requests[0].tag).shouldBeEmpty()
            waitFor(ids[1], ClientDownloadState.FINISHED)
            findFolders(requests[1].tag).size shouldBe 1
        }

        test("jobs in the archive") {
            val first = finish(request(listOf(PostedFile("movie.mkv", random(1)))))
            api.get("history", "name" to "delete", "value" to first.id)
            val second = finish(request(listOf(PostedFile("movie.mkv", random(1)))))
            client.find(ids = setOf(first.id, second.id)).map { it.id }.toSet() shouldBe setOf(first.id, second.id)
            client.find(tag = first.tags.single()).single().folder shouldBe first.folder
            connected.remove(first.id, withFiles = true)
            client.find(ids = setOf(first.id)).shouldBeEmpty()
            first.serverFolder().exists() shouldBe false
            second.serverFolder().exists() shouldBe true
        }
    })

private val JsonObject.status: String? get() = text("status")
