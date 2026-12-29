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
package anystream.client

import anystream.client.api.InMemoryDataStore
import anystream.models.UserId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Instant

class ShownRequestNewsTest :
    FunSpec({
        test("what was told is kept for each user") {
            val shown = ShownRequestNews(InMemoryDataStore())
            val time = Instant.parse("2026-12-28T10:00:00.123Z")
            shown.read(UserId("a")).shouldBeNull()
            shown.write(UserId("a"), time)
            shown.read(UserId("a")) shouldBe time
            shown.read(UserId("b")).shouldBeNull()
        }
    })
