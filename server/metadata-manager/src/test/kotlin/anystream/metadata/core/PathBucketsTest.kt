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
package anystream.metadata.core

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import kotlin.random.Random

class PathBucketsTest :
    FunSpec({

        test("uses the last two characters of the id, lowercased") {
            pathBucketFor("67f3738dfed7af2957858e82") shouldBe "82"
            pathBucketFor("67F3738DFED7AF2957858E82") shouldBe "82"
        }

        test("falls back to a fixed bucket when the id is shorter than two chars") {
            pathBucketFor("") shouldBe "00"
            pathBucketFor("a") shouldBe "00"
        }

        test("two-char ids return themselves") {
            pathBucketFor("ab") shouldBe "ab"
        }

        test("buckets distribute roughly evenly across a representative id sample") {
            // 10k random hex ObjectId-shaped ids should cover most of the 256
            // possible buckets and stay well below any "everything piles into
            // a handful of buckets" failure mode. The exact uniformity isn't
            // guaranteed by the function, so we just assert that we cover at
            // least 200 buckets (78%+) and no single bucket holds more than
            // 5% of the population.
            val rng = Random(seed = 0xA5A5_5A5AL)
            val hex = "0123456789abcdef"
            val ids = (1..10_000).map {
                buildString(24) { repeat(24) { append(hex[rng.nextInt(16)]) } }
            }
            val histogram = ids.groupingBy { pathBucketFor(it) }.eachCount()
            histogram.size shouldBeGreaterThan 200
            val largest = histogram.values.max()
            (largest <= ids.size / 20) shouldBe true
            // Sanity: every bucket is exactly two chars, so the keyspace is
            // bounded even before we measure distribution.
            histogram.keys.filter { it.length != 2 } shouldHaveSize 0
        }
    })
