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
package anystream.ui.video

import anystream.client.RefreshRateMode
import anystream.ui.util.findRefreshRateModes
import kotlin.test.Test
import kotlin.test.assertEquals

class RefreshRateMatcherTest {
    private fun modes(
        vararg rates: Float,
        width: Int = 3840,
    ) = rates.map { DisplayMode(id = (it * 1000).toInt() + width, width, height = width * 9 / 16, refreshRate = it) }

    private val television = modes(23.976f, 24f, 25f, 29.97f, 30f, 50f, 59.94f, 60f) + modes(24f, 60f, 120f, width = 1920)

    private fun List<DisplayMode>.find(
        frameRate: Double,
        current: DisplayMode = first { it.refreshRate == 60f },
    ) = findDisplayMode(frameRate, current, supported = this)?.also { assertEquals(current.width, it.width) }?.refreshRate

    @Test
    fun `a television uses the rate of the video or twice as much`() {
        mapOf(
            24000 / 1001.0 to 23.976f,
            24.0 to 24f,
            25.0 to 50f,
            30000 / 1001.0 to 59.94f,
            50.0 to 50f,
            60000 / 1001.0 to 59.94f,
            60.0 to 60f,
        ).forEach { (frameRate, expected) -> assertEquals(expected, television.find(frameRate), "$frameRate fps") }
    }

    @Test
    fun `a rate that is almost the same is used when there is no better one`() {
        assertEquals(24f, modes(24f, 60f).find(24000 / 1001.0))
        assertEquals(60f, modes(50f, 60f).find(60000 / 1001.0))
    }

    @Test
    fun `nothing is switched when it doesn't help`() {
        assertEquals(null, modes(60f).find(24.0))
        assertEquals(null, television.find(119.88))
        val phone = modes(60f, 90f, 120f)
        assertEquals(120f, phone.find(24.0))
        assertEquals(120f, phone.find(60.0, current = phone.last()))
    }

    @Test
    fun `older versions can't promise a switch without interruption`() {
        assertEquals(RefreshRateMode.entries, findRefreshRateModes(30))
        assertEquals(listOf(RefreshRateMode.ALWAYS, RefreshRateMode.OFF), findRefreshRateModes(29))
    }
}
