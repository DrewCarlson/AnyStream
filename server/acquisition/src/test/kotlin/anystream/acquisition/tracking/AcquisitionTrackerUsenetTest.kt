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
package anystream.acquisition.tracking

import anystream.acquisition.download.newsServer
import anystream.acquisition.download.slot
import anystream.db.bindTestDatabase
import anystream.models.AcquisitionId
import anystream.models.AcquisitionKeptReason
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionState
import anystream.models.AcquisitionWaitingReason
import anystream.models.DownloadClientType
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.time.Duration.Companion.minutes

class AcquisitionTrackerUsenetTest :
    FunSpec({
        val db by bindTestDatabase()

        suspend fun setUp(): TrackerFixture = TrackerFixture(db).also { it.addClient(DownloadClientType.SABNZBD) }

        /** Until the job is loading. */
        suspend fun TrackerFixture.start(name: String = MOVIE): AcquisitionId {
            addMovie()
            val id = add(targetOf("movie"), NZB, name)
            repeat(2) { poll() }
            return id
        }

        /** Which SABnzbd has given to it. */
        suspend fun TrackerFixture.jobOf(id: AcquisitionId): String = row(id).clientKey.shouldNotBeNull()

        fun folderOf(id: AcquisitionId) = "complete/anystream/$MOVIE [${tagOf(id)}]"

        suspend fun TrackerFixture.finishWith(
            id: AcquisitionId,
            vararg files: String,
        ) {
            files.forEach { writeFile("${folderOf(id)}/$it") }
            usenet.finish(jobOf(id), storage = "/downloads/${folderOf(id)}")
        }

        test("a job is started, unpacked and given to the import") {
            setUp().run {
                addMovie()
                val id = add(targetOf("movie"), NZB, "$MOVIE{{hidden-password}}")
                row(id).releaseTitle shouldBe MOVIE
                poll()
                usenet.requests.single { it["mode"] == "addfile" }.run {
                    get("password") shouldBe "hidden-password"
                    get("priority") shouldBe "-2"
                }
                row(id).run {
                    state shouldBe AcquisitionState.CHECKING
                    clientKey shouldBe usenet.queue
                        .single()["nzo_id"]
                        ?.jsonPrimitive
                        ?.content
                }
                // The names of its files are random, which is no reason to refuse it.
                poll()
                row(id).state shouldBe AcquisitionState.DOWNLOADING
                usenet.changes.takeLast(2).map { it["name"] to it["value"] } shouldContainExactly
                    listOf("resume" to jobOf(id), "rename" to jobOf(id))

                usenet.change(jobOf(id)) {
                    put("status", "Downloading")
                    put("mbleft", "50.00")
                }
                poll()
                row(id).leftBytes shouldBe 52_428_800
                usenet.finish(jobOf(id), status = "Extracting")
                poll()
                row(id).state shouldBe AcquisitionState.DOWNLOADING
                finishWith(id, "movie.mkv")
                poll()
                row(id).run {
                    state shouldBe AcquisitionState.IMPORTING
                    folder shouldBe "/downloads/${folderOf(id)}"
                }
                importer.requests shouldContainExactly listOf(id to false)
            }
        }

        test("programs and archives in the unpacked files") {
            val cases = listOf("setup.exe" to AcquisitionReason.DANGEROUS_FILE, "movie.part1.rar" to AcquisitionReason.ARCHIVE)
            setUp().run {
                cases.forEachIndexed { index, (file, reason) ->
                    val title = "movie$index"
                    addMovie(title)
                    val id = add(targetOf(title), NZB, "$index$MOVIE")
                    repeat(2) { poll() }
                    writeFile("${folderOf(id)}/$file")
                    usenet.finish(jobOf(id), storage = "/downloads/${folderOf(id)}")
                    poll()
                    row(id).run {
                        state shouldBe AcquisitionState.FAILED
                        this.reason shouldBe reason
                        reasonDetail shouldBe file
                    }
                    importer.requests.shouldBeEmpty()
                    poll()
                    usenet.history.shouldBeEmpty()
                }
            }
        }

        test("why a job failed") {
            val cases = listOf(
                Triple("Aborted, cannot be completed", AcquisitionReason.INCOMPLETE, true),
                Triple("Aborted, encryption detected", AcquisitionReason.NEEDS_PASSWORD, false),
                Triple("Unpacking failed, CRC error", AcquisitionReason.UNPACKING_FAILED, false),
                Triple("Aborted, unwanted extension detected", AcquisitionReason.DANGEROUS_FILE, false),
            )
            setUp().run {
                cases.forEachIndexed { index, (message, reason, expires) ->
                    val title = "movie$index"
                    addMovie(title)
                    val id = add(targetOf(title), NZB, "$index$MOVIE")
                    repeat(2) { poll() }
                    usenet.finish(jobOf(id), status = "Failed", message = message)
                    poll()
                    row(id).run {
                        state shouldBe AcquisitionState.FAILED
                        this.reason shouldBe reason
                    }
                    val expiry = findBlocked(id, title).shouldNotBeNull().expiresAt
                    (expiry != null) shouldBe expires
                    poll()
                    usenet.history.shouldBeEmpty()
                    row(id).clientRemoval.shouldBeNull()
                }
            }
        }

        test("a full disk isn't the fault of the release") {
            setUp().run {
                val id = start()
                usenet.finish(jobOf(id), status = "Failed", message = "Unpacking failed, write error or disk is full?")
                poll()
                row(id).run {
                    state shouldBe AcquisitionState.NEEDS_ATTENTION
                    reason shouldBe AcquisitionReason.CLIENT_DISK_FULL
                }
                findBlocked(id, "movie").shouldBeNull()

                queue.retry(id, everybody)
                usenet.requests.last { it["mode"] == "retry" }["value"] shouldBe jobOf(id)
                repeat(2) { poll() }
                row(id).state shouldBe AcquisitionState.DOWNLOADING
            }
        }

        test("a job that somebody stopped waits for a decision") {
            setUp().run {
                val id = start()
                usenet.finish(jobOf(id), status = "Failed", message = "Post-processing was aborted")
                poll()
                row(id).run {
                    state shouldBe AcquisitionState.NEEDS_ATTENTION
                    reason shouldBe AcquisitionReason.REMOVED_IN_CLIENT
                }
            }
        }

        test("space is needed for the archives and what is in them") {
            setUp().run {
                usenet.freeGigabytes = "1.1"
                val id = start()
                row(id).run {
                    state shouldBe AcquisitionState.CHECKING
                    waitingReason shouldBe AcquisitionWaitingReason.NOT_ENOUGH_SPACE
                }
                usenet.freeGigabytes = "1.3"
                poll()
                row(id).state shouldBe AcquisitionState.DOWNLOADING
            }
        }

        test("why nothing is loaded is said as long as SABnzbd is paused") {
            setUp().run {
                val id = start()
                usenet.isPaused = true
                poll()
                row(id).waitingReason shouldBe AcquisitionWaitingReason.CLIENT_PAUSED
                usenet.warnings = """[{"type":"WARNING","text":"Too little diskspace forcing PAUSE","time":1766830000}]"""
                poll()
                row(id).waitingReason shouldBe AcquisitionWaitingReason.NOT_ENOUGH_SPACE
                usenet.isPaused = false
                poll()
                row(id).waitingReason.shouldBeNull()
            }
        }

        test("files of a job that SABnzbd has forgotten are deleted when it's removed") {
            setUp().run {
                val id = start()
                finishWith(id, "movie.mkv")
                writeFile("complete/anystream/$MOVIE [anystream-other]/movie.mkv")
                poll()
                usenet.categories["anystream"] = "/downloads/complete/anystream"
                // Its history was deleted there, which leaves the files.
                usenet.history.clear()
                queue.remove(id, withFiles = true, isBlocked = false, everybody)
                repeat(10) { poll(1.minutes) }
                row(id).clientRemoval.shouldBeNull()
                hasFile(folderOf(id)) shouldBe false
                hasFile("complete/anystream/$MOVIE [anystream-other]/movie.mkv") shouldBe true
            }
        }

        /** With limits of half a minute, and a job that has loaded a half. */
        suspend fun setUpImpatient(): Pair<TrackerFixture, AcquisitionId> {
            val fixture = TrackerFixture(db)
            fixture.addClient(DownloadClientType.SABNZBD) { it.copy(startLimitMinutes = 0.5, stalledLimitMinutes = 0.5) }
            val id = fixture.start()
            fixture.usenet.change(fixture.jobOf(id)) { put("mbleft", "50.00") }
            fixture.poll()
            return fixture to id
        }

        suspend fun TrackerFixture.pollTimes(count: Int) = repeat(count) { poll() }

        suspend fun TrackerFixture.shouldHaveFailed(id: AcquisitionId) =
            row(id).run { state to reason } shouldBe (AcquisitionState.FAILED to AcquisitionReason.STALLED)

        test("a job that loads nothing anymore is given up, and only its own data is removed") {
            val (fixture, id) = setUpImpatient()
            fixture.run {
                writeFile("complete/anystream/Other [anystream-other]/movie.mkv")
                val job = jobOf(id)
                pollTimes(5)
                row(id).state shouldBe AcquisitionState.DOWNLOADING
                usenet.change(job) { put("mbleft", "49.00") }
                pollTimes(6)
                row(id).state shouldBe AcquisitionState.DOWNLOADING
                poll()
                shouldHaveFailed(id)
                findBlocked(id, "movie").shouldNotBeNull().expiresAt.shouldNotBeNull()
                poll()
                usenet.queue.shouldBeEmpty()
                usenet.changes.last().run {
                    listOf(get("mode"), get("name"), get("value"), get("del_files")) shouldBe listOf("queue", "delete", job, "1")
                }
                row(id).run { clientRemoval to keptReason } shouldBe (null to null)
                hasFile("complete/anystream/Other [anystream-other]/movie.mkv") shouldBe true
            }
        }

        test("a job that never starts to load when it's its turn is given up") {
            val fixture = TrackerFixture(db)
            fixture.addClient(DownloadClientType.SABNZBD) { it.copy(stalledLimitMinutes = 0.5) }
            fixture.run {
                val id = start()
                pollTimes(8)
                shouldHaveFailed(id)
            }
        }

        test("time in which a job can't be loaded doesn't count") {
            val (fixture, id) = setUpImpatient()
            fixture.run {
                val job = jobOf(id)

                suspend fun shouldGoOn(reason: String) =
                    withClue(reason) {
                        pollTimes(20)
                        row(id).state shouldBe AcquisitionState.DOWNLOADING
                        // Counts from the start again.
                        usenet.change(job) {
                            val left = usenet.queue
                                .single { it["nzo_id"]?.jsonPrimitive?.content == job }
                                .getValue("mbleft")
                                .jsonPrimitive.content
                                .toDouble()
                            put("mbleft", "${left - 1}")
                        }
                        poll()
                    }
                usenet.isPaused = true
                shouldGoOn("SABnzbd is paused")
                usenet.isPaused = false

                usenet.change(job) { put("status", "Paused") }
                shouldGoOn("The job is paused")
                usenet.change(job) { put("status", "Propagating") }
                shouldGoOn("It's too new")
                usenet.change(job) { put("status", "Downloading") }

                val other = slot("SABnzbd_nzo_other") {
                    put("filename", "Of a person")
                    put("cat", "movies")
                    put("status", "Downloading")
                }
                usenet.queue.add(0, other)
                shouldGoOn("Another one is in front of it")
                usenet.queue.remove(other)

                val outages = listOf(
                    emptyList(),
                    listOf(newsServer(isActive = false, connections = 0)),
                    listOf(newsServer(connections = 0), newsServer(isActive = false, connections = 0)),
                )
                for (servers in outages) {
                    usenet.servers = servers
                    shouldGoOn("$servers")
                }
                usenet.servers = listOf(newsServer(connections = 0), newsServer())

                usenet.isUnreachable = true
                pollTimes(20)
                usenet.isUnreachable = false
                pollTimes(6)
                row(id).state shouldBe AcquisitionState.DOWNLOADING
                poll()
                shouldHaveFailed(id)
            }
        }

        test("a job behind one that is stuck isn't to blame") {
            val (fixture, id) = setUpImpatient()
            fixture.run {
                addMovie("other")
                val second = add(targetOf("other"), NZB, "Other.$MOVIE")
                pollTimes(3)
                row(second).state shouldBe AcquisitionState.DOWNLOADING
                pollTimes(3)
                shouldHaveFailed(id)
                row(second).run { state to idleSeconds } shouldBe (AcquisitionState.DOWNLOADING to 0L)
            }
        }

        test("a job that is paused isn't given up when the limit gets shorter than what it has waited") {
            val fixture = TrackerFixture(db)
            fixture.addClient(DownloadClientType.SABNZBD)
            fixture.run {
                val id = start()
                pollTimes(12)
                usenet.change(jobOf(id)) { put("status", "Paused") }
                poll()
                addClient(DownloadClientType.SABNZBD) { it.copy(stalledLimitMinutes = 0.5) }
                pollTimes(5)
                row(id).state shouldBe AcquisitionState.DOWNLOADING
            }
        }

        test("extracting has its own limit, which only counts without progress") {
            val fixture = TrackerFixture(db)
            fixture.addClient(DownloadClientType.SABNZBD) { it.copy(startLimitMinutes = 0.5) }
            fixture.run {
                val id = start()
                val job = jobOf(id)
                usenet.finish(job, status = "Queued")
                pollTimes(20)
                repeat(20) {
                    usenet.finish(job, status = "Repairing", activity = "Repairing: $it%")
                    pollTimes(3)
                }
                repeat(20) {
                    usenet.finish(job, status = "Extracting", activity = "Unpacking: $it/20")
                    pollTimes(3)
                }
                row(id).state shouldBe AcquisitionState.DOWNLOADING
                pollTimes(4)
                shouldHaveFailed(id)
                poll()
                usenet.requests.last { it["mode"] == "cancel_pp" }["value"] shouldBe job
                usenet.history.shouldBeEmpty()
                row(id).clientRemoval.shouldBeNull()
            }
        }

        test("moving files and scripts can take any time") {
            val (fixture, id) = setUpImpatient()
            fixture.run {
                for (status in listOf("Moving", "Running")) {
                    usenet.finish(jobOf(id), status = status, activity = status)
                    pollTimes(20)
                    row(id).state shouldBe AcquisitionState.DOWNLOADING
                }
            }
        }

        test("what the client did while the server was off isn't known, so extracting has its whole time again") {
            val (fixture, id) = setUpImpatient()
            fixture.run {
                usenet.finish(jobOf(id), status = "Extracting", activity = "Unpacking: 1/2")
                pollTimes(6)
                restart()
                pollTimes(6)
                row(id).state shouldBe AcquisitionState.DOWNLOADING
                pollTimes(1)
                shouldHaveFailed(id)
            }
        }

        test("a job that finishes after it was given up stays with its files") {
            val (fixture, id) = setUpImpatient()
            fixture.run {
                pollTimes(6)
                shouldHaveFailed(id)
                finishWith(id, "movie.mkv")
                pollTimes(3)
                hasFile("${folderOf(id)}/movie.mkv") shouldBe true
                usenet.history.size shouldBe 1
                row(id).run {
                    clientRemoval.shouldBeNull()
                    keptReason shouldBe AcquisitionKeptReason.FINISHED_AFTER_ALL
                }

                // A person can still remove it.
                usenet.categories["anystream"] = "/downloads/complete/anystream"
                queue.remove(id, withFiles = true, isBlocked = false, everybody)
                pollTimes(3)
                hasFile("${folderOf(id)}/movie.mkv") shouldBe false
            }
        }

        test("the folder of a job that was given up stays when SABnzbd has lost it meanwhile") {
            val (fixture, id) = setUpImpatient()
            fixture.run {
                usenet.categories["anystream"] = "/downloads/complete/anystream"
                pollTimes(6)
                shouldHaveFailed(id)
                finishWith(id, "movie.mkv")
                usenet.history.clear()
                repeat(10) { poll(1.minutes) }
                row(id).clientRemoval.shouldBeNull()
                hasFile("${folderOf(id)}/movie.mkv") shouldBe true
            }
        }

        test("a job without a title isn't given up") {
            val fixture = TrackerFixture(db)
            fixture.addClient(DownloadClientType.SABNZBD) { it.copy(startLimitMinutes = 0.5, stalledLimitMinutes = 0.5) }
            fixture.run {
                val id = add(target = null, source = NZB, name = MOVIE)
                pollTimes(20)
                row(id).state shouldBe AcquisitionState.DOWNLOADING
            }
        }

        test("a job without a title is finished when it's unpacked") {
            setUp().run {
                val id = add(target = null, source = NZB, name = MOVIE)
                poll()
                usenet.requests.single { it["mode"] == "addfile" }["priority"] shouldBe "-100"
                poll()
                usenet.finish(jobOf(id), storage = "/downloads/complete/anystream")
                poll()
                row(id).state shouldBe AcquisitionState.FINISHED
                poll(1.minutes)
                usenet.history.map { it["nzo_id"].toString() } shouldContain "\"${jobOf(id)}\""
                importer.requests.shouldBeEmpty()
            }
        }
    })
