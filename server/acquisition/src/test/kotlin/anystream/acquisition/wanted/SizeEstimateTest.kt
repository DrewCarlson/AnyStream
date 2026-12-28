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
package anystream.acquisition.wanted

import anystream.db.QualityProfileDao
import anystream.db.TEST_PROFILE
import anystream.db.bindTestDatabase
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

class SizeEstimateTest :
    FunSpec({
        val db by bindTestDatabase()

        test("the size of a movie follows its length and the target of the profile") {
            val profile = QualityProfileDao(db).find(TEST_PROFILE).shouldNotBeNull().toProfile()
            val size = profile.estimateBytes(100.minutes)
            size shouldBe 4_500_000_000
            profile.estimateBytes(200.minutes) shouldBe 2 * size
            profile.copy(sizes = emptyList()).estimateBytes(100.minutes) shouldBe size
            profile.estimateBytes(null) shouldBe profile.estimateBytes(Duration.ZERO)
        }

        test("an episode of unknown length is shorter than a movie") {
            val profile = QualityProfileDao(db).find(TEST_PROFILE).shouldNotBeNull().toProfile()
            profile.estimateBytes(null, USUAL_EPISODE_RUNTIME) shouldBe profile.estimateBytes(45.minutes)
            profile.estimateBytes(20.minutes, USUAL_EPISODE_RUNTIME) shouldBe profile.estimateBytes(20.minutes)
        }
    })
