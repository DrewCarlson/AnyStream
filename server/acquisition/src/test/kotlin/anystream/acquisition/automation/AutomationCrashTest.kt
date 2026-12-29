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
package anystream.acquisition.automation

import anystream.db.bindTestDatabase
import anystream.models.AcquisitionState
import anystream.models.StoredSearchPurpose
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import org.jooq.DSLContext
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

private val WRITTEN_TABLES = listOf(
    "acquisition",
    "acquisition_item",
    "acquisition_event",
    "release_search",
    "release_search_result",
    "wanted_item",
    "release_feed",
    "release_provider_request",
)

/** More than one round has. */
private const val WRITES = 18

/** Nothing can be stored anymore after so many writes, as if the server had stopped there. */
private suspend fun DSLContext.stopAfter(
    writes: Int,
    action: suspend () -> Unit,
): Int {
    execute("CREATE TABLE writes (left_count INTEGER NOT NULL)")
    execute("INSERT INTO writes VALUES ($writes)")
    val names = WRITTEN_TABLES.flatMap { table -> listOf("INSERT", "UPDATE", "DELETE").map { table to it } }
    names.forEach { (table, kind) ->
        execute(
            """CREATE TRIGGER stop_${table}_$kind BEFORE $kind ON $table BEGIN
            SELECT RAISE(ABORT, 'The server has stopped') WHERE (SELECT left_count FROM writes) = 0;
            UPDATE writes SET left_count = left_count - 1; END""",
        )
    }
    val failure = runCatching { action() }.exceptionOrNull()
    val left = fetchValue("SELECT left_count FROM writes") as Int
    if (left > 0) failure?.let { throw it }
    names.forEach { (table, kind) -> execute("DROP TRIGGER stop_${table}_$kind") }
    execute("DROP TABLE writes")
    return left
}

/** The server stops after each of its writes while it chooses and starts a download. */
class AutomationCrashTest :
    FunSpec({
        val db by bindTestDatabase()

        /** The movie is downloaded once in the end, whether that has happened before the stop or not. */
        suspend fun AutomationFixture.checkStop(writes: Int) {
            val left = db.stopAfter(writes) { work() }
            // Otherwise not all of them were tried.
            if (writes == WRITES) {
                left shouldBeGreaterThan 0
                findDownloads() shouldHaveSize 1
            }
            restart()
            advance(1.days)
            val download = findDownloads().single()
            download.state shouldBe AcquisitionState.SENDING
            download.releaseTitle shouldBe RIVER_1080
        }

        for (writes in 0..WRITES) {
            test("a new release is only downloaded once when the server stops after $writes writes") {
                AutomationFixture(db).setUp().run {
                    val site = addSite()
                    addMovie()
                    advance(1.hours)
                    site.publish(RIVER_1080, 1)
                    site.publish(RIVER_720, 2)
                    clock.advance(15.minutes)
                    checkStop(writes)
                }
            }

            test("a planned search only starts one download when the server stops after $writes writes") {
                AutomationFixture(db).setUp().run {
                    val site = addSite(hasLatest = false)
                    addMovie()
                    site.publish(RIVER_1080, 1)
                    site.publish(RIVER_720, 2)
                    checkStop(writes)
                }
            }

            test("a release that has waited is only downloaded once when the server stops after $writes writes") {
                AutomationFixture(db).setUp().run {
                    val site = addSite(hasLatest = false)
                    val movie = addMovie()
                    site.publish(RIVER_1080, 1)
                    site.publish(RIVER_720, 2)
                    val freeBytes = tracking.libraryDisk.freeBytes
                    tracking.libraryDisk.freeBytes = 0
                    work()
                    findStored(movie)?.purpose shouldBe StoredSearchPurpose.WAITING
                    tracking.libraryDisk.freeBytes = freeBytes
                    clock.advance(10.minutes)
                    checkStop(writes)
                }
            }
        }
    })
