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
package anystream.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import anystream.models.MetadataId
import anystream.models.VideoQuality
import anystream.presentation.prepared.PreparedTarget
import anystream.presentation.prepared.PreparedVersionModel
import anystream.presentation.prepared.PreparedVersionsModel
import anystream.ui.media.MediaScreen
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.milliseconds

class PreparedVersionsTest :
    FunSpec({
        test("versions are ordered with the remote, and only ready ones are deleted after a question") {
            val done = mutableListOf<String>()
            val target = PreparedTarget(MetadataId("a"), "Title")
            val queued = PreparedVersionModel(1, "Title", "720p", "Queued", problem = null, canRetry = false, isQueued = true)
            val ready = queued.copy(id = 2, quality = "480p", state = "Ready", isQueued = false)
            val versions = PreparedVersionsModel(
                targets = listOf(target),
                target = target,
                versions = listOf(queued, ready),
                qualities = listOf(VideoQuality(1080, 8_000_000)),
                onOrder = { done += "order ${it.height}" },
                onDelete = { done += "delete ${it.id}" },
            )
            var model by mutableStateOf(movieModel)
            ScreenFixture { MediaScreen(model, {}, {}, {}, {}) }.use { screen ->
                model = model.copy(preparedVersions = versions)
                screen.advance(600.milliseconds)
                screen.focused shouldBe "1080p · 8 Mbps"
                screen.press(Key.DirectionCenter)
                done shouldBe listOf("order 1080")
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Cancel: Title, 720p"
                screen.press(Key.DirectionCenter)
                done.last() shouldBe "delete 1"
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Delete: Title, 480p"
                screen.press(Key.DirectionCenter)
                done.last() shouldBe "delete 1"
                screen.focused shouldBe "Cancel"
            }
        }
    })
