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
package anystream.service.acquisition

import anystream.acquisition.importing.LibraryImports
import anystream.db.LibraryDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

class LibraryImportChecksTest :
    FunSpec({
        val db by bindTestDatabase()
        val scope by bindForTest({ CoroutineScope(SupervisorJob() + Dispatchers.Default) }, { it.cancel() })

        test("libraries are checked at the start and on request, also after a check that failed") {
            val count = AtomicInteger()
            val imports = mockk<LibraryImports> {
                coEvery { check(any()) } answers { if (count.incrementAndGet() == 2) error("Disconnected") }
            }
            val checks = LibraryImportChecks(imports, LibraryDao(db))
            scope.launch { checks.run() }
            for (expected in 1..3) {
                eventually(5.seconds) { count.get() shouldBe expected }
                checks.request()
            }
            eventually(5.seconds) { count.get() shouldBe 4 }
        }
    })
