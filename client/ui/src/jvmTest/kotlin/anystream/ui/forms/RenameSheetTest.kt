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
package anystream.ui.forms

import anystream.presentation.rename.RenameAction
import anystream.presentation.rename.RenamePanel
import anystream.presentation.rename.RenameRow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.seconds

class RenameSheetTest :
    FunSpec({
        Device.entries.forEach { device ->
            test("review shows both paths and waits for confirmation on ${device.name.lowercase()}") {
                var applied = false
                val row = RenameRow("/movies", before = "Alen.mkv", after = "Alien.mkv")
                val confirm = RenameAction("Rename", primary = true) { applied = true }
                val review = RenamePanel("Review changes", listOf(row), listOf(confirm))
                device.show { RenameSheet(review, busy = false, message = null, onBack = {}) }.use { screen ->
                    screen.advance(1.seconds)
                    screen.names shouldContainAll listOf("Review changes", "Alen.mkv", "→ Alien.mkv", "Back", "Rename")
                    applied shouldBe false
                    screen.click("Rename")
                    applied shouldBe true
                }
            }
        }
    })
