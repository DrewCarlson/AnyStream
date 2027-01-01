/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.music

import anystream.ui.music.visualizer.*
import kotlinx.browser.document
import kotlin.test.Test
import kotlin.test.assertEquals

class WebSceneTest {
    @Test
    fun allScenesDrawWithWebGL() {
        // Headless browsers without a graphics driver cannot create a context.
        val gl = document.createElement("canvas").asDynamic().getContext("webgl") ?: return
        val timeline = Timeline()
        repeat(192) { timeline.add(Sound(.6f, .3f, .5f)) }
        for (index in titles.indices) {
            val renderer = WebScene(gl, checkNotNull(shaderScene(index)))
            try {
                renderer.resize(300, 150, false)
                renderer.draw(timeline.frame(index, 0, false))
                assertEquals(0, gl.getError() as Int, titles[index])
            } finally {
                renderer.close()
            }
        }
    }
}
