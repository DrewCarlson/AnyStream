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

import anystream.db.bindTestDatabase
import anystream.models.AcquisitionId
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionState
import anystream.models.AcquisitionWaitingReason
import anystream.models.DownloadClientType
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

                queue.retry(id, replacesFile = false, everybody)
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
