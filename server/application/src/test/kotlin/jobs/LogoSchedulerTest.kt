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
package anystream.jobs

import anystream.db.SettingsDao
import anystream.db.TestLibrary
import anystream.db.TitleLogoDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.tables.references.METADATA
import anystream.library.observability.NotificationBus
import anystream.metadata.core.LogoResult
import anystream.metadata.core.TitleLogos
import anystream.models.ImageType
import anystream.models.MetadataId
import anystream.models.api.ActivityPauseRequest
import anystream.models.api.Notification
import anystream.service.stream.TranscodeSessionManager
import io.kotest.assertions.nondeterministic.continually
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.comparables.shouldBeGreaterThanOrEqualTo
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val DONE_WAIT = 30.milliseconds

class LogoSchedulerTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val pause by bindForTest({ createPause(db) })
        val bus by bindForTest({ NotificationBus() })

        /** The titles that the provider was asked for. */
        val asked = CopyOnWriteArrayList<String>()
        var answer: (String) -> LogoResult = { LogoResult.NONE }
        var isEncoding = false
        val manager = mockk<TranscodeSessionManager> { every { isEncodingVideo } answers { isEncoding } }

        beforeTest {
            asked.clear()
            answer = { LogoResult.NONE }
            isEncoding = false
        }

        /** The first one was added last. */
        suspend fun addMovies(
            vararg names: String,
            age: Duration = 60.minutes,
        ) = names.forEachIndexed { index, name ->
            library.addMovie(name)
            val addedAt = Clock.System.now() - age - index.minutes
            db
                .update(METADATA)
                .set(METADATA.REMOTE_ID, "wire:movie:$name")
                .set(METADATA.CREATED_AT, addedAt)
                .where(METADATA.ID.eq(MetadataId(name)))
                .execute()
        }

        suspend fun runScheduler(
            pace: LogoPace = LogoPace(ZERO, ZERO, 10.milliseconds, 1.minutes, DONE_WAIT, 10.milliseconds),
            block: suspend (TitleLogos) -> Unit,
        ) = coroutineScope {
            val logos = spyk(TitleLogos(db, mockk(), mockk(), mockk()))
            coEvery { logos.update(any(), any(), any()) } coAnswers {
                thirdArg<suspend () -> Unit>()()
                val id = firstArg<MetadataId>().value
                asked += id
                answer(id)
            }
            val work = BackgroundWork(manager, pause, maxFiles = 1).apply { pollInterval = 10.milliseconds }
            val job = launch(Dispatchers.IO) { LogoScheduler(logos, TitleLogoDao(db), SettingsDao(db), work, bus, pace).run() }
            try {
                block(logos)
            } finally {
                job.cancelAndJoin()
            }
        }

        suspend fun awaitAsked(vararg names: String) {
            eventually(5.seconds) { asked shouldContainExactly names.toList() }
            continually(150.milliseconds) { asked shouldContainExactly names.toList() }
        }

        test("every title is asked for once, the newest first, also after a restart") {
            addMovies("a", "b", "c")
            answer = { name -> if (name == "b") error("The server stops") else LogoResult.NONE }
            runScheduler { eventually(5.seconds) { asked.take(2) shouldContainExactly listOf("a", "b") } }
            answer = { LogoResult.NONE }
            asked.clear()
            runScheduler { awaitAsked("b", "c") }
            asked.clear()
            addMovies("new", age = 2.minutes)
            runScheduler { awaitAsked("new") }
            asked.clear()
            runScheduler { awaitAsked() }
        }

        test("titles that were just loaded come first and aren't asked for again") {
            addMovies("a", "b")
            runScheduler { logos ->
                awaitAsked("a", "b")
                // As long as it's that new, only the request asks for it.
                addMovies("new", age = ZERO)
                logos.request(MetadataId("new"))
                logos.request(MetadataId("a"))
                eventually(5.seconds) { asked.drop(2).toSet() shouldBe setOf("new", "a") }
                db
                    .update(METADATA)
                    .set(METADATA.CREATED_AT, Clock.System.now() - 5.minutes)
                    .where(METADATA.ID.eq(MetadataId("new")))
                    .execute()
                continually(150.milliseconds) { asked.size shouldBe 4 }
            }
        }

        test("apps are told about a new logo") {
            addMovies("a")
            answer = { LogoResult.SAVED }
            coroutineScope {
                val change = async(start = CoroutineStart.UNDISPATCHED) {
                    bus.events.first { it is Notification.MediaImageChanged } as Notification.MediaImageChanged
                }
                runScheduler { change.await().run { metadataId to imageType shouldBe (MetadataId("a") to ImageType.LOGO) } }
            }
        }

        test("no title is lost while the provider is away") {
            addMovies("a", "b", "c", "d")
            var isAway = true
            answer = { if (isAway) LogoResult.NO_ANSWER else LogoResult.NONE }
            runScheduler {
                eventually(5.seconds) { asked.size shouldBeGreaterThanOrEqualTo 6 }
                SettingsDao(db).getText("artwork.logo_progress") shouldBe ""
                isAway = false
                eventually(5.seconds) { asked.takeLast(4).toSet() shouldBe setOf("a", "b", "c", "d") }
            }
        }

        test("titles that the provider has a problem with don't hold up the others") {
            addMovies("a", "b", "c", "d", "e")
            answer = { if (it in setOf("a", "b", "c", "e")) LogoResult.NO_ANSWER else LogoResult.NONE }
            runScheduler { logos ->
                eventually(5.seconds) { ("d" in asked) shouldBe true }
                eventually(5.seconds) { asked.count { it == "e" } shouldBeGreaterThanOrEqualTo 1 }
                asked.count { it == "d" } shouldBe 1
                logos.request(MetadataId("d"))
                eventually(5.seconds) { asked.count { it == "d" } shouldBe 2 }
            }
        }

        test("it waits for scans, viewers who need the processor and a pause") {
            addMovies("a", "b", "c")
            db.execute(
                "INSERT INTO job (stage, target_kind, target_id, target_path, state, next_attempt_at, created_at, updated_at) " +
                    "VALUES ('DISCOVER', 'DIRECTORY', 'x', '/x', 'RUNNING', 0, 0, 0)",
            )
            runScheduler {
                continually(150.milliseconds) { asked.shouldBeEmpty() }
                isEncoding = true
                db.execute("DELETE FROM job")
                continually(150.milliseconds) { asked.shouldBeEmpty() }
                pause.set(ActivityPauseRequest(isPaused = true))
                isEncoding = false
                continually(150.milliseconds) { asked.shouldBeEmpty() }
                pause.set(ActivityPauseRequest(isPaused = false))
                awaitAsked("a", "b", "c")
            }
        }

        test("requests keep their distance") {
            addMovies("a", "b", "c")
            val start = TimeSource.Monotonic.markNow()
            runScheduler(LogoPace(ZERO, request = 200.milliseconds)) { eventually(5.seconds) { asked.size shouldBe 3 } }
            start.elapsedNow() shouldBeGreaterThanOrEqualTo 400.milliseconds
        }
    })
