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
package anystream.presentation.media

import anystream.client.json
import anystream.models.MediaLinkId
import anystream.models.api.Scene
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.present
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.minutes

class ScenesTest :
    FunSpec({
        test("the scenes belong to the file they were loaded for") {
            val server = FakeServer()
            val scene = Scene("Start", 0.minutes, "/api/image/previews/file/0.jpg")
            server.bodies["/api/medialink/file/scenes"] = { json.encodeToString(listOf(scene)) }
            val client = server.client()
            present({ produceScenes(client, MediaLinkId("file")) ?: MediaScreenModel.Loading }) { models ->
                models.awaitModel<SceneListModel>() shouldBe
                    SceneListModel(MediaLinkId("file"), listOf(scene.copy(pictureUrl = "https://test.local${scene.pictureUrl}")))
            }
        }
    })
