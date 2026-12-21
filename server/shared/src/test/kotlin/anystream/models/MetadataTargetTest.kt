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
package anystream.models

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.serialization.json.Json

class MetadataTargetTest :
    FunSpec({

        val json = Json { encodeDefaults = true }

        test("Show round-trips") {
            val original: MetadataTarget = MetadataTarget.Show(MetadataId("md_show"))
            val text = json.encodeToString(MetadataTarget.serializer(), original)
            json.decodeFromString(MetadataTarget.serializer(), text) shouldBe original
        }

        test("Season round-trips") {
            val original: MetadataTarget = MetadataTarget.Season(MetadataId("md_season"))
            val text = json.encodeToString(MetadataTarget.serializer(), original)
            val decoded = json.decodeFromString(MetadataTarget.serializer(), text)
            decoded.shouldBeInstanceOf<MetadataTarget.Season>()
            decoded.id shouldBe MetadataId("md_season")
        }

        test("Episode round-trips") {
            val original: MetadataTarget = MetadataTarget.Episode(MetadataId("md_ep"))
            val text = json.encodeToString(MetadataTarget.serializer(), original)
            json.decodeFromString(MetadataTarget.serializer(), text) shouldBe original
        }

        test("Movie round-trips") {
            val original: MetadataTarget = MetadataTarget.Movie(MetadataId("md_movie"))
            val text = json.encodeToString(MetadataTarget.serializer(), original)
            json.decodeFromString(MetadataTarget.serializer(), text) shouldBe original
        }

        test("Book round-trips") {
            val original: MetadataTarget = MetadataTarget.Book(MetadataId("md_book"))
            val text = json.encodeToString(MetadataTarget.serializer(), original)
            json.decodeFromString(MetadataTarget.serializer(), text) shouldBe original
        }

        test("variants are not interchangeable") {
            val show: MetadataTarget = MetadataTarget.Show(MetadataId("md_x"))
            val movie: MetadataTarget = MetadataTarget.Movie(MetadataId("md_x"))
            (show == movie) shouldBe false
        }
    })
