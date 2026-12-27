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
package anystream.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import anystream.client.SubtitleBackground
import anystream.client.SubtitleColor
import anystream.client.SubtitleStyle
import anystream.ui.video.SubtitleEdge
import anystream.ui.video.SubtitleLook
import anystream.ui.video.toLook
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class SubtitleStyleSettingsTest :
    FunSpec({
        test("a box replaces the outline") {
            SubtitleStyle().toLook() shouldBe SubtitleLook()
            SubtitleStyle(color = SubtitleColor.GREEN, background = SubtitleBackground.BLACK).toLook() shouldBe
                SubtitleLook(color = Color(0xFF7CF37C), edge = SubtitleEdge.NONE, background = Color.Black)
        }
    })
