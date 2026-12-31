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
package anystream.ui.components

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.models.Person
import anystream.models.TagId
import anystream.ui.ScreenFixture
import anystream.ui.util.ImageProvider
import anystream.ui.util.LocalImageProvider
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class PersonImageTest :
    FunSpec({
        test("a picture is only loaded when there can be one") {
            val asked = mutableSetOf<TagId>()
            val images = object : ImageProvider {
                override fun url(
                    imageType: String,
                    metadataId: MetadataId,
                    width: Int,
                ): String = "file:///missing"

                override fun url(
                    imageType: String,
                    tagId: TagId,
                    width: Int,
                ): String = "file:///missing".also { asked += tagId }
            }
            ScreenFixture(isTelevision = false) {
                CompositionLocalProvider(LocalImageProvider provides images) {
                    listOf(true, false, null).forEach { PersonImage(Person(TagId("$it"), "Ann Bell", null, it), 72.dp) }
                }
            }.use {}
            asked shouldBe setOf(TagId("true"), TagId("null"))
        }
    })
