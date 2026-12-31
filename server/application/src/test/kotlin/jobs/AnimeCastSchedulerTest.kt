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

import anystream.db.bindTestDatabase
import anystream.library.workers.MetadataRefresher
import anystream.metadata.core.AnimeCasts
import anystream.metadata.core.CastUpdate
import anystream.models.MetadataId
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class AnimeCastSchedulerTest :
    FunSpec({
        val db by bindTestDatabase()

        test("titles are asked for one after the other, and an error doesn't stop the others") {
            val waiting = ArrayDeque(listOf("a", "error", "b"))
            val asked = CopyOnWriteArrayList<String>()
            val casts = mockk<AnimeCasts> {
                coEvery { updateNext(any()) } coAnswers {
                    val title = waiting.removeFirstOrNull()
                    title?.let(asked::add)
                    check(title != "error")
                    title?.let { CastUpdate(MetadataId(it), isChanged = it == "b") }
                }
            }
            val refresher = mockk<MetadataRefresher>(relaxed = true)
            val work = BackgroundWork(mockk(), createPause(db), maxFiles = 1)
            val job = launch { AnimeCastScheduler(casts, refresher, work, 10.milliseconds, 20.milliseconds).run() }
            eventually(5.seconds) { asked shouldContainExactly listOf("a", "error", "b") }
            eventually(5.seconds) { coVerify { refresher.publishCast(MetadataId("b")) } }
            job.cancelAndJoin()
            coVerify(exactly = 1) { refresher.publishCast(any()) }
        }
    })
