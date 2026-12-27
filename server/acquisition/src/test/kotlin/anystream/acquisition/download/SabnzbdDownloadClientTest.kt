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
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put
import java.io.IOException

private const val TAG = "anystream-1"
private const val ID = "SABnzbd_nzo_abc"
private val NZB_FILE = DownloadSource.ofNzbFile("""<?xml version="1.0"?><nzb xmlns="x"></nzb>""".encodeToByteArray())
private val NZB_LINK = DownloadSource.ofNzbLink("https://indexer.test/get?id=1&apikey=hidden-indexer-key")

private suspend fun problemOf(request: suspend () -> Unit): DownloadClientProblem {
    val error = shouldThrow<DownloadClientException> { request() }
    error.stackTraceToString() shouldNotContain "hidden"
    return error.problem
}

class SabnzbdDownloadClientTest :
    FunSpec({
        test("it's checked, and gets a category with its own folder") {
            val server = FakeSabnzbd()
            val status = sabnzbdClient(server).check()
            status.version shouldBe "4.5.1"
            status.categories shouldContainExactly listOf("movies", "anystream")
            status.isCategoryMissing shouldBe false
            status.folder shouldBe "/downloads/complete/anystream"
            status.freeBytes shouldBe 173_409_304_576
            status.unpacks shouldBe true
            status.removesDownloads shouldBe false
            status.isPaused shouldBe false
            status.warnings.shouldBeEmpty()
            server.categories["anystream"] shouldBe "anystream"
        }

        test("the folder of a category on Windows") {
            val server = FakeSabnzbd().apply { completeFolder = """C:\Downloads""" }
            sabnzbdClient(server).check().folder shouldBe """C:\Downloads\anystream"""
            server.categories["anystream"] = """D:\Usenet"""
            sabnzbdClient(server).check().folder shouldBe """D:\Usenet"""
        }

        test("settings that get in the way are found") {
            val server = FakeSabnzbd()
            server.categories["AnyStream"] = "files*"
            server.sorters = """[{"name":"Movies","is_active":1,"sort_cats":["movies","anystream"]}]"""
            server.settings += mapOf("enable_unrar" to "0", "history_retention_option" to "all-delete", "no_dupes" to "2")
            server.warnings =
                """[{"text":"Failed: https://indexer.test/?apikey=hidden-indexer-key","type":"WARNING","time":2},
                    {"text":"The key is $SABNZBD_KEY","type":"ERROR","time":1},{"text":"Started","type":"INFO","time":3}]"""
            val status = sabnzbdClient(server, folder = "/other").check()
            status.unpacks shouldBe false
            status.removesDownloads shouldBe true
            status.folder shouldBe "/downloads/complete/files"
            val (noFolders, otherFolder, sorted, duplicates) = status.warnings
            noFolders shouldContain "folder for each download"
            otherFolder shouldContain "/downloads/complete/files"
            sorted shouldContain "sorts the category"
            duplicates shouldContain "duplicates"
            status.warnings.drop(4) shouldContainExactly listOf("Failed: ***", "The key is ***")
            // The present category is left as it is.
            server.categories.size shouldBe 3
        }

        test("a sorter for others doesn't matter") {
            val server = FakeSabnzbd()
            server.sorters = """[{"is_active":1,"sort_cats":["movies"]},{"is_active":0,"sort_cats":["anystream"]}]"""
            sabnzbdClient(server).check().warnings.shouldBeEmpty()
        }

        test("nothing is added without the category") {
            val server = FakeSabnzbd().apply { isLocked = true }
            val client = sabnzbdClient(server)
            client.check().isCategoryMissing shouldBe true
            problemOf { client.add(DownloadRequest(NZB_FILE, TAG, "Movie")) } shouldBe DownloadClientProblem.REFUSED
            server.queue.shouldBeEmpty()
        }

        test("an NZB file is added once") {
            val server = FakeSabnzbd()
            val client = sabnzbdClient(server)
            val request = DownloadRequest(NZB_FILE, TAG, "Movie/2020 {{word}} password=x").apply {
                waitsForStart = true
                password = "hidden-archive-password"
            }
            val id = client.add(request)
            // Also with a client that has just been started.
            sabnzbdClient(server).add(request) shouldBe id

            val form = server.requests.single { it["mode"] == "addfile" }
            form["nzbname"] shouldBe "Movie 2020 word password x [$TAG]"
            form["cat"] shouldBe "anystream"
            form["priority"] shouldBe "-2"
            form["pp"] shouldBe "3"
            form["password"] shouldBe "hidden-archive-password"
            form["file"] shouldBe "$TAG.nzb"

            val download = client.find(tag = TAG).single()
            download.id shouldBe id
            download.state shouldBe ClientDownloadState.WAITING_FOR_START
            download.name shouldBe "Movie 2020 word password x"
            download.tags shouldBe setOf(TAG)
            download.isOwn shouldBe true
            client.start(id)
            server.changes.last() shouldBe mapOf("mode" to "queue", "name" to "resume", "value" to id)
        }

        test("the address of an NZB file stays hidden while it's loaded") {
            val server = FakeSabnzbd()
            val client = sabnzbdClient(server)
            val request = DownloadRequest(NZB_LINK, TAG, "Movie")
            val id = client.add(request)
            client.add(request) shouldBe id

            val download = client.list(onlyOwn = true).single()
            download.state shouldBe ClientDownloadState.LOADING_METADATA
            download.name shouldBe "Trying to fetch NZB from ***"
            download.tags shouldBe setOf(TAG)
        }

        test("a job that wasn't accepted") {
            val client = sabnzbdClient(FakeSabnzbd().apply { acceptsJobs = false })
            problemOf { client.add(DownloadRequest(NZB_FILE, TAG, "Movie")) } shouldBe DownloadClientProblem.REFUSED
            val sources = listOf(
                DownloadSource.ofNzbFile("<html>hidden</html>".encodeToByteArray()) to DownloadClientProblem.INVALID_SOURCE,
                DownloadSource.ofNzbLink("file:///hidden") to DownloadClientProblem.INVALID_SOURCE,
                DownloadSource.ofMagnetLink("magnet:?hidden") to DownloadClientProblem.NOT_SUPPORTED,
            )
            sources.forEach { (source, problem) -> problemOf { client.add(DownloadRequest(source, TAG, "Movie")) } shouldBe problem }
        }

        test("the queue and the history are one list") {
            val server = FakeSabnzbd()
            server.queue += slot("SABnzbd_nzo_1") {
                put("filename", "Movie [$TAG]")
                put("status", "Downloading")
                put("cat", "anystream")
                put("mbleft", "25.00")
                put("timeleft", "1:02:03:04")
            }
            server.queue += slot("SABnzbd_nzo_2") {
                put("filename", "Other")
                put("status", "Queued")
                put("cat", "movies")
            }
            // It got into the history between the two requests.
            server.history += slot("SABnzbd_nzo_1") {
                put("name", "Movie [$TAG]")
                put("status", "Verifying")
                put("category", "anystream")
                put("bytes", 100)
            }
            val client = sabnzbdClient(server)
            val (other, movie) = client.list(onlyOwn = false)
            other.name shouldBe "Other"
            other.isOwn shouldBe false
            movie.state shouldBe ClientDownloadState.VERIFYING

            server.history.clear()
            val download = client.list(onlyOwn = true).single()
            download.sizeBytes shouldBe 104_857_600
            download.leftBytes shouldBe 26_214_400
            download.bytesPerSecond shouldBe 1_327_104
            download.secondsLeft shouldBe 93_784
        }

        test("long histories are read completely") {
            val server = FakeSabnzbd()
            repeat(1_001) {
                server.history += slot("SABnzbd_nzo_$it") {
                    put("name", "Movie $it")
                    put("status", "Completed")
                    put("category", "anystream")
                }
            }
            sabnzbdClient(server).list(onlyOwn = true).size shouldBe 1_001
        }

        test("a finished job") {
            val server = FakeSabnzbd()

            suspend fun finish(folder: String): ClientDownload {
                server.history.clear()
                server.history += slot(ID) {
                    put("name", "Movie [$TAG]")
                    put("status", "Completed")
                    put("category", "anystream")
                    put("storage", folder)
                    put("bytes", 2_436_906_376)
                }
                return sabnzbdClient(server).find(tag = TAG).single()
            }
            val download = finish("/downloads/complete/anystream/Movie [$TAG]")
            download.state shouldBe ClientDownloadState.FINISHED
            download.folder shouldBe "/downloads/complete/anystream/Movie [$TAG]"
            download.isFolderExclusive shouldBe true
            download.sizeBytes shouldBe 2_436_906_376
            finish("""C:\Downloads\Movie [$TAG].1""").isFolderExclusive shouldBe true
            finish("/downloads/complete/anystream").isFolderExclusive shouldBe false

            // With a single file or folder in it, SABnzbd tells the path of that one.
            listOf(
                "/downloads/complete/anystream/Movie [$TAG]" to "/movie.mkv",
                "/downloads/complete/anystream/Movie [$TAG].2" to "/Movie [$TAG].mkv",
                "/downloads/complete/anystream/Movie_[$TAG]" to "/Movie.2020-GRP/movie.mkv",
                """C:\Downloads\Movie [$TAG]""" to """\movie.mkv""",
            ).forEach { (folder, content) ->
                finish(folder + content).run {
                    this.folder shouldBe folder
                    isFolderExclusive shouldBe true
                }
            }
            // A file of the job between those of others, and the folder of another job.
            listOf("/downloads/Movie [$TAG].mkv", "/downloads/Movie [${TAG}0]/movie.mkv").forEach { path ->
                finish(path).run {
                    folder shouldBe path
                    isFolderExclusive shouldBe false
                }
            }
            sabnzbdClient(server).findFiles(ID).shouldBeEmpty()
        }

        test("jobs in the archive are found") {
            val server = FakeSabnzbd()
            server.archive += slot(ID) {
                put("name", "Movie [$TAG]")
                put("status", "Completed")
                put("category", "anystream")
            }
            val client = sabnzbdClient(server)
            client.find(tag = TAG).map { it.id } shouldContainExactly listOf(ID)
            client.find(ids = setOf(ID, "all")).map { it.id } shouldContainExactly listOf(ID)
            client.find(ids = setOf("all")).shouldBeEmpty()
        }

        test("the states of a job") {
            val server = FakeSabnzbd()
            val client = sabnzbdClient(server)

            suspend fun queued(
                status: String,
                left: String = "25.00",
                label: String = "DUPLICATE",
            ): ClientDownload {
                server.queue.clear()
                server.queue += slot(ID) {
                    put("filename", "Movie")
                    put("status", status)
                    put("cat", "anystream")
                    put("mbleft", left)
                    put("labels", JsonArray(listOf(JsonPrimitive(label))))
                }
                return client.list(onlyOwn = true).single()
            }
            queued("Propagating").state shouldBe ClientDownloadState.QUEUED
            queued("Fetching").state shouldBe ClientDownloadState.DOWNLOADING
            queued("Paused").state shouldBe ClientDownloadState.PAUSED
            queued("Paused", left = "100.00").state shouldBe ClientDownloadState.WAITING_FOR_START
            queued("New").state shouldBe ClientDownloadState.UNKNOWN
            queued("Paused", label = "ENCRYPTED").failure shouldBe ClientDownloadFailure.NEEDS_PASSWORD

            server.queue.clear()

            suspend fun finished(status: String): ClientDownloadState {
                server.history.clear()
                server.history += slot(ID) {
                    put("name", "Movie")
                    put("status", status)
                    put("category", "anystream")
                    put("storage", "/downloads")
                }
                val download = client.list(onlyOwn = true).single()
                // Its files aren't there yet.
                if (status != "Completed") download.folder.shouldBeNull()
                return download.state
            }
            listOf("Queued", "QuickCheck", "Verifying", "Repairing", "Fetching").forEach {
                finished(it) shouldBe ClientDownloadState.VERIFYING
            }
            finished("Extracting") shouldBe ClientDownloadState.EXTRACTING
            finished("Moving") shouldBe ClientDownloadState.MOVING
            finished("Running") shouldBe ClientDownloadState.MOVING
            finished("Completed") shouldBe ClientDownloadState.FINISHED
        }

        test("why a job failed") {
            mapOf(
                "Aborted, cannot be completed - https://sabnzbd.org/not-complete" to ClientDownloadFailure.INCOMPLETE,
                "Repair failed, not enough repair blocks (12 short)" to ClientDownloadFailure.INCOMPLETE,
                "Unpacking failed, archive requires a password" to ClientDownloadFailure.NEEDS_PASSWORD,
                "Aborted, encryption detected" to ClientDownloadFailure.NEEDS_PASSWORD,
                "Unpacking failed, write error or disk is full?" to ClientDownloadFailure.DISK_FULL,
                "Unpacking failed, CRC error" to ClientDownloadFailure.UNPACKING_FAILED,
                "Aborted, unwanted extension detected" to ClientDownloadFailure.DANGEROUS_FILE,
                "Post-processing was aborted" to ClientDownloadFailure.ABORTED,
                "Script failed" to ClientDownloadFailure.OTHER,
            ).forEach { (message, failure) -> findSabnzbdFailure(message) shouldBe failure }

            val server = FakeSabnzbd()
            server.history += slot(ID) {
                put("name", "Movie [$TAG]")
                put("status", "Failed")
                put("category", "anystream")
                put("fail_message", "URL Fetching failed; https://indexer.test/?apikey=hidden-indexer-key")
            }
            cleanClientText("Can't be completed - https://sabnzbd.org/not-complete", secret = null) shouldBe "Can't be completed"
            val download = sabnzbdClient(server).list(onlyOwn = true).single()
            download.state shouldBe ClientDownloadState.FAILED
            download.message shouldBe "URL Fetching failed; ***"
        }

        test("the numbers of files don't depend on their state") {
            val server = FakeSabnzbd()
            server.queue += slot(ID) { put("filename", "Movie") }
            val (first, second) = sabnzbdClient(server).findFiles(ID)
            first.path shouldBe "a.01"
            first.sizeBytes shouldBe 103_287_413
            first.leftBytes shouldBe 1_048_576
            second.index shouldBe 1
            second.leftBytes shouldBe 0
        }

        test("jobs are removed from the queue and the history") {
            val server = FakeSabnzbd()
            val client = sabnzbdClient(server)
            // SABnzbd would remove everything.
            client.remove("all", withFiles = true)
            problemOf { client.pause("all") } shouldBe DownloadClientProblem.NOT_FOUND
            server.changes.shouldBeEmpty()

            server.queue += slot(ID) { put("filename", "Movie") }
            client.remove(ID, withFiles = true)
            server.changes.single() shouldBe mapOf("mode" to "queue", "name" to "delete", "value" to ID, "del_files" to "1")

            fun addFinished(status: String) {
                server.requests.clear()
                server.history += slot(ID) {
                    put("name", "Movie")
                    put("status", status)
                }
            }
            val removal = mapOf("mode" to "history", "name" to "delete", "value" to ID, "archive" to "0", "del_files" to "0")
            addFinished("Completed")
            problemOf { client.pause(ID) } shouldBe DownloadClientProblem.NOT_SUPPORTED
            client.remove(ID, withFiles = false)
            server.changes shouldContainExactly listOf(removal)

            addFinished("Extracting")
            client.remove(ID, withFiles = false)
            server.changes shouldContainExactly listOf(mapOf("mode" to "cancel_pp", "value" to ID), removal)
            server.history.shouldBeEmpty()
        }

        test("a job that SABnzbd doesn't stop isn't removed") {
            val server = FakeSabnzbd().apply { stopsAfter = 1_000 }
            server.history += slot(ID) {
                put("name", "Movie [$TAG]")
                put("status", "Repairing")
            }
            problemOf { sabnzbdClient(server).remove(ID, withFiles = false) } shouldBe DownloadClientProblem.REFUSED
            server.changes.map { it["mode"] } shouldContainExactly listOf("cancel_pp")
        }

        test("the category is used as SABnzbd writes it") {
            val server = FakeSabnzbd()
            val client = sabnzbdClient(server, category = "AnyStream")
            client.add(DownloadRequest(NZB_FILE, TAG, "Movie"))
            server.queue.single()["cat"] shouldBe JsonPrimitive("anystream")
            client.list(onlyOwn = true).size shouldBe 1
            sabnzbdClient(server, category = "AnyStream").list(onlyOwn = true).single().isOwn shouldBe true

            // One that a person has written with capitals in its settings.
            server.categories += "Films" to "films"
            val films = sabnzbdClient(server, category = "films")
            films.add(DownloadRequest(NZB_FILE, "anystream-2", "Movie"))
            server.queue.last()["cat"] shouldBe JsonPrimitive("Films")
            films.list(onlyOwn = true).size shouldBe 1
        }

        test("a wrong key isn't tried again until it's checked") {
            val server = FakeSabnzbd()
            val client = sabnzbdClient(server, key = "hidden-wrong")
            problemOf { client.list(onlyOwn = true) } shouldBe DownloadClientProblem.LOGIN_REFUSED
            val count = server.requests.size
            repeat(5) { problemOf { client.list(onlyOwn = true) } shouldBe DownloadClientProblem.LOGIN_REFUSED }
            server.requests.size shouldBe count
            problemOf { client.check() } shouldBe DownloadClientProblem.LOGIN_REFUSED

            problemOf { sabnzbdClient(server, key = null).check() } shouldBe DownloadClientProblem.LOGIN_REFUSED
        }

        test("the key that can only add") {
            val server = FakeSabnzbd()
            problemOf { sabnzbdClient(server, key = SABNZBD_NZB_KEY).check() } shouldBe DownloadClientProblem.KEY_TOO_LIMITED
            server.queue.shouldBeEmpty()
        }

        test("an old version") {
            problemOf { sabnzbdClient(FakeSabnzbd("3.7.2")).check() } shouldBe DownloadClientProblem.VERSION_TOO_OLD
        }

        test("the address with the key is in no error") {
            fun client(engine: MockEngine) =
                SabnzbdDownloadClient(
                    DownloadClientConfig("id", "name", "http://sabnzbd.test", null, SABNZBD_KEY, "anystream", null),
                    engine,
                )
            val timeout = client(MockEngine { throw HttpRequestTimeoutException(it.url.toString(), 1) })
            problemOf { timeout.list(onlyOwn = true) } shouldBe DownloadClientProblem.UNREACHABLE
            val gone = client(MockEngine { throw IOException("No answer from ${it.url}") })
            problemOf { gone.list(onlyOwn = true) } shouldBe DownloadClientProblem.UNREACHABLE
            val broken = client(MockEngine { throw IllegalStateException("${it.url}") })
            problemOf { broken.list(onlyOwn = true) } shouldBe DownloadClientProblem.UNEXPECTED_ANSWER
            val page = client(MockEngine { respond("<html>${it.url}</html>") })
            problemOf { page.list(onlyOwn = true) } shouldBe DownloadClientProblem.UNEXPECTED_ANSWER
            val closed = client(MockEngine { respond("Access denied for ${it.url}", HttpStatusCode.Forbidden) })
            problemOf { closed.list(onlyOwn = true) } shouldBe DownloadClientProblem.LOGIN_REFUSED

            var count = 0
            val redirect = client(
                MockEngine {
                    count++
                    respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "http://other.test/${it.url.encodedQuery}"))
                },
            )
            problemOf { redirect.list(onlyOwn = true) } shouldBe DownloadClientProblem.UNEXPECTED_ANSWER
            count shouldBe 1
        }
    })
