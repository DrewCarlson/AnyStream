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

import anystream.acquisition.provider.ReleaseProtocol
import anystream.models.DownloadClientId
import anystream.models.DownloadClientRow
import anystream.models.DownloadClientType
import anystream.models.DownloadProtocol
import anystream.models.api.PathMapping
import com.google.common.jimfs.Configuration
import com.google.common.jimfs.Jimfs
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.awaitCancellation
import java.net.ConnectException
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.exists
import kotlin.io.path.writeText
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource

private const val FOLDER = "/downloads/Movie [anystream-1]"

/** Fails with the [problem] when there is one. */
private class StubClient : DownloadClient {
    var problem: DownloadClientProblem? = null
    var requests = 0
    val downloads = mutableListOf<ClientDownload>()
    val removed = mutableListOf<Pair<String, Boolean>>()
    var isClosed = false
    var onStop: () -> Unit = {}
    var categoryFolder: String? = null

    override val id = "id"
    override val name = "Client"
    override val protocol = ReleaseProtocol.USENET
    override val abilities = DownloadClientAbilities()

    private fun <T> answer(value: T): T {
        requests++
        problem?.let { throw DownloadClientException(it, "Failed") }
        return value
    }

    override suspend fun check() = answer(DownloadClientStatus("1"))

    override suspend fun add(request: DownloadRequest) = answer("id")

    override suspend fun list(onlyOwn: Boolean) = answer(downloads)

    override suspend fun find(
        tag: String?,
        ids: Set<String>,
        infoHashes: Set<String>,
    ) = answer(downloads.filter { it.id in ids })

    override suspend fun findFiles(id: String) = answer(emptyList<ClientFile>())

    override suspend fun start(
        id: String,
        skippedFiles: Set<Int>,
    ) = answer(Unit)

    override suspend fun findCategoryFolder() = categoryFolder

    override suspend fun pause(id: String) = answer(Unit)

    override suspend fun resume(id: String) = answer(Unit)

    override suspend fun stopProcessing(id: String) = answer(Unit).also { onStop() }

    override fun close() {
        isClosed = true
    }

    override suspend fun remove(
        id: String,
        withFiles: Boolean,
    ) = answer(Unit).also { removed += id to withFiles }
}

class ConnectedDownloadClientTest :
    FunSpec({
        val time = TestTimeSource()
        val fs = Jimfs.newFileSystem(Configuration.unix())
        val paths = PathMapper(listOf(PathMapping("/downloads", "/data")), fs)

        val libraries = listOf(fs.getPath("/data/media/movies"))

        fun connect(client: DownloadClient?) = ConnectedDownloadClient(SETTINGS, client, paths, { libraries }, 100.milliseconds, time)

        suspend fun ConnectedDownloadClient.findProblem(isTest: Boolean = false): DownloadClientProblem? =
            try {
                ask(isTest) { check() }
                null
            } catch (e: DownloadClientException) {
                e.problem
            }

        test("a refused login is only tried again after a while, or by a test") {
            listOf(DownloadClientProblem.LOGIN_REFUSED, DownloadClientProblem.KEY_TOO_LIMITED).forEach { problem ->
                val client = StubClient().apply { this.problem = problem }
                val connection = connect(client)
                repeat(3) { connection.findProblem() shouldBe problem }
                client.requests shouldBe 1

                time += 11.minutes
                repeat(3) { connection.findProblem() shouldBe problem }
                client.requests shouldBe 2

                connection.findProblem(isTest = true) shouldBe problem
                client.requests shouldBe 3
                connection.findProblem() shouldBe problem
                client.requests shouldBe 3

                client.problem = null
                connection.findProblem(isTest = true) shouldBe null
                connection.findProblem() shouldBe null
            }
        }

        test("a client that has blocked the server works again afterwards") {
            val client = StubClient().apply { problem = DownloadClientProblem.LOGIN_REFUSED }
            val connection = connect(client)
            connection.findProblem() shouldBe DownloadClientProblem.LOGIN_REFUSED
            client.problem = null
            connection.findProblem() shouldBe DownloadClientProblem.LOGIN_REFUSED
            time += 11.minutes
            repeat(2) { connection.findProblem() shouldBe null }
        }

        test("other problems are tried again at once") {
            val client = StubClient().apply { problem = DownloadClientProblem.UNREACHABLE }
            val connection = connect(client)
            connection.findProblem() shouldBe DownloadClientProblem.UNREACHABLE
            client.problem = null
            connection.findProblem() shouldBe null
        }

        test("a client is closed after its last request") {
            val client = StubClient()
            val connection = connect(client)
            connection.ask {
                connection.close()
                client.isClosed shouldBe false
            }
            client.isClosed shouldBe true
            connection.findProblem() shouldBe DownloadClientProblem.UNREACHABLE
            client.requests shouldBe 0

            val unused = StubClient()
            connect(unused).close()
            unused.isClosed shouldBe true
        }

        test("without a password that can be read, nothing is asked") {
            connect(client = null).findProblem(isTest = true) shouldBe DownloadClientProblem.LOGIN_REFUSED
        }

        test("clients that hang or fail in another way have a problem too") {
            val connection = connect(StubClient())

            suspend fun problemOf(request: suspend () -> Unit) =
                shouldThrow<DownloadClientException> { connection.ask { request() } }.problem
            problemOf { awaitCancellation() } shouldBe DownloadClientProblem.UNREACHABLE
            problemOf { throw ConnectException() } shouldBe DownloadClientProblem.UNREACHABLE
            problemOf { error("Broken") } shouldBe DownloadClientProblem.UNEXPECTED_ANSWER
            shouldThrow<AlreadyAddedException> { connection.ask<Unit> { throw AlreadyAddedException("other") } }.id shouldBe "other"
        }

        fun finished(
            path: String? = FOLDER,
            isExclusive: Boolean = true,
            state: ClientDownloadState = ClientDownloadState.FINISHED,
        ) = ClientDownload("job", "Movie", state).apply {
            folder = path
            isFolderExclusive = isExclusive
        }

        val files = fs.getPath("/data/Movie [anystream-1]")
        val other = fs.getPath("/data/Other/other.mkv")

        fun createFiles() {
            files.resolve("Subs").createDirectories()
            files.resolve("movie.mkv").writeText("movie")
            files.resolve("Subs/movie.srt").writeText("text")
            other.createParentDirectories().writeText("other")
        }

        test("the server deletes finished files that the client leaves") {
            val client = StubClient().apply { downloads += finished() }
            createFiles()
            connect(client).remove("job", withFiles = false)
            files.resolve("movie.mkv").exists() shouldBe true
            connect(client).remove("job", withFiles = true)
            files.exists() shouldBe false
            other.exists() shouldBe true
            // They can be gone already, like after an import.
            connect(client).remove("job", withFiles = true)
            client.removed shouldContainExactly listOf("job" to false, "job" to true, "job" to true)
        }

        test("a download stays when its files can't be deleted") {
            createFiles()
            listOf(
                finished(isExclusive = false),
                finished(path = null),
                finished(path = "/downloads/../etc"),
                finished(path = "/elsewhere/Movie [anystream-1]"),
            ).forEach { download ->
                val client = StubClient().apply { downloads += download }
                shouldThrow<DownloadClientException> { connect(client).remove("job", withFiles = true) }.problem shouldBe
                    DownloadClientProblem.FILES_NOT_DELETED
                client.removed.shouldBeEmpty()
            }
            files.resolve("movie.mkv").exists() shouldBe true
        }

        test("a folder with a library or other downloads is never deleted, whatever the client says") {
            createFiles()
            val movie = libraries
                .single()
                .resolve("movie.mkv")
                .createParentDirectories()
                .also { it.writeText("movie") }
            fs.getPath("/data/link").createSymbolicLinkPointingTo(fs.getPath("/data/media"))
            val neighbor = ClientDownload("other", "Other", ClientDownloadState.FINISHED).apply { folder = "/downloads/shared/Other" }
            fs.getPath("/data/shared/Other").createDirectories()
            for (path in listOf(
                "/downloads",
                "/downloads/media",
                "/downloads/media/movies",
                "/downloads/link/movies",
                "/downloads/shared",
                "/downloads/usenet",
            )) {
                withClue(path) {
                    val client = StubClient().apply {
                        downloads += finished(path)
                        downloads += neighbor
                        categoryFolder = "/downloads/usenet/anystream"
                    }
                    fs.getPath("/data/usenet/anystream").createDirectories()
                    shouldThrow<DownloadClientException> { connect(client).remove("job", withFiles = true) }.problem shouldBe
                        DownloadClientProblem.FILES_NOT_DELETED
                    client.removed.shouldBeEmpty()
                }
            }
            movie.exists() shouldBe true
            files.resolve("movie.mkv").exists() shouldBe true
            fs.getPath("/data/shared/Other").exists() shouldBe true
            fs.getPath("/data/usenet/anystream").exists() shouldBe true
        }

        test("files of failed downloads that are unpacked already are deleted as well") {
            val failed = fs.getPath("/data/_FAILED_Movie [anystream-1]").createDirectories()
            failed.resolve("movie.mkv").writeText("movie")
            val client = StubClient().apply { downloads += finished(state = ClientDownloadState.EXTRACTING) }
            // It gets another folder when it's stopped.
            client.onStop = {
                client.downloads.clear()
                client.downloads += finished("/downloads/_FAILED_Movie [anystream-1]", state = ClientDownloadState.FAILED)
            }
            connect(client).remove("job", withFiles = true)
            failed.exists() shouldBe false
            client.removed shouldContainExactly listOf("job" to true)
        }

        test("the client deletes unfinished files, and all of them when it can") {
            createFiles()
            listOf("/elsewhere/Movie [anystream-1]", """C:\Movie [anystream-1]""", null).forEach { path ->
                val unfinished = StubClient().apply { downloads += finished(path, path != null, ClientDownloadState.FAILED) }
                connect(unfinished).remove("job", withFiles = true)
                unfinished.removed shouldContainExactly listOf("job" to true)
            }

            val able = StubClient().apply {
                abilities.deletesFinishedFiles = true
                downloads += finished()
            }
            connect(able).remove("job", withFiles = true)
            able.removed shouldContainExactly listOf("job" to true)
            files.exists() shouldBe true
        }
    })

private val SETTINGS = DownloadClientRow(
    id = DownloadClientId("id"),
    type = DownloadClientType.SABNZBD,
    protocol = DownloadProtocol.USENET,
    name = "Client",
    isEnabled = true,
    url = "http://client.test",
    username = null,
    secret = null,
    category = "anystream",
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
)
