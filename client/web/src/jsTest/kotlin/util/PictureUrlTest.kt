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
package anystream.util

import kotlin.test.Test
import kotlin.test.assertEquals

class PictureUrlTest {
    @Test
    fun knowsTheTypeOfThePicture() {
        assertEquals("data:image/jpeg;base64,/9gB", byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1).toImageUrl())
        assertEquals("data:image/webp;base64,UklGRg==", "RIFF".encodeToByteArray().toImageUrl())
    }
}
