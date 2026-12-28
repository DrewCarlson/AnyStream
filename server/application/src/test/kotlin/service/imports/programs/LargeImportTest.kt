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
package anystream.service.imports.programs

import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.models.api.ProgramPreviewGroup
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

private const val MOVIES = 10_000
private const val EVENTS = 100_000

private fun usedMemory(): Long {
    System.gc()
    return Runtime.getRuntime().run { totalMemory() - freeMemory() }
}

class LargeImportTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()

        test("a preview of many movies with a long history only keeps what it needs") {
            ImportServer(db, fs).use { server ->
                with(server.prepare()) {
                    radarr.movies = (1..MOVIES).map { FakeMovie(it, "Movie $it", file = FakeFile(it, "/movies/Movie $it/Movie $it.mkv")) }
                    radarr.events =
                        (1..EVENTS).map { FakeEvent(IMPORTED, it % MOVIES + 1001, "Movie.$it.1080p.WEB-DL.x264-GROUP", "id$it", it) }
                    val before = usedMemory()
                    preview().run {
                        problem.shouldBeNull()
                        titleCounts.single().run {
                            group shouldBe ProgramPreviewGroup.NEW
                            count shouldBe MOVIES
                        }
                    }
                    (usedMemory() - before) shouldBeLessThan 100_000_000L
                }
            }
        }
    })
