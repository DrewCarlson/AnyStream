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
package anystream.acquisition.importing

import anystream.models.MetadataId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class TitleLocksTest :
    FunSpec({
        test("somebody who doesn't want to wait gets nothing, and the title is free afterwards") {
            val locks = TitleLocks()
            val movie = MetadataId("movie")
            locks.withLock(movie) {
                locks.withLockWithin(movie, 20.milliseconds) { "done" }.shouldBeNull()
                locks.withLockWithin(MetadataId("other"), 20.milliseconds) { "done" } shouldBe "done"
            }
            repeat(2) { locks.withLockWithin(movie, 5.seconds) { "done" } shouldBe "done" }
        }
    })
