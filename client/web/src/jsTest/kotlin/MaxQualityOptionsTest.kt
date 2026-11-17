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
package anystream.screens.settings.sections

import anystream.client.maxQualityOptions
import anystream.models.VideoQuality
import kotlin.test.Test
import kotlin.test.assertEquals

class MaxQualityOptionsTest {
    @Test
    fun startsWithTheOriginal() {
        val labels = maxQualityOptions(null).map { it.second }
        assertEquals(
            listOf(
                "Original",
                "4K · 20 Mbps",
                "1080p · 8 Mbps",
                "1080p · 5 Mbps",
                "720p · 3 Mbps",
                "480p · 1.5 Mbps",
                "360p · 700 kbps",
            ),
            labels,
        )
    }

    @Test
    fun containsEveryStoredQualityOnce() {
        val usual = VideoQuality(720, 3_000_000)
        assertEquals(maxQualityOptions(null), maxQualityOptions(usual))
        val unusual = VideoQuality(1080, 12_000_000)
        assertEquals(unusual to "1080p · 12 Mbps", maxQualityOptions(unusual)[2])
    }
}
