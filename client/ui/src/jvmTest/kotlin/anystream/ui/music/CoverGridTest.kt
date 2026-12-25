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
package anystream.ui.music

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import anystream.ui.ScreenFixture
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class CoverGridTest :
    FunSpec({
        test("two cards are next to each other on phones, also with larger text") {
            // An odd number of pixels can't be divided equally.
            listOf(360, 375, 390, 393, 402, 411).forEach { width ->
                ScreenFixture(
                    width = width * 3,
                    height = 2400,
                    density = Density(3f, fontScale = 1.5f),
                    isTelevision = false,
                    hasTabs = false,
                    screens = mapOf(
                        "grid" to {
                            CoverGrid(minCardWidth = 150.dp) {
                                items(2) { index ->
                                    Box(Modifier.fillMaxWidth().height(50.dp).semantics { contentDescription = "Card $index" })
                                }
                            }
                        },
                    ),
                ).use { screen ->
                    withClue(width) { screen.boundsOf("Card 1").top shouldBe screen.boundsOf("Card 0").top }
                }
            }
        }
    })
