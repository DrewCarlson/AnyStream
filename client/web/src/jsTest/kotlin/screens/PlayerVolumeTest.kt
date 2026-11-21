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
package anystream.screens

import anystream.libs.VjsPlayer
import kotlin.test.Test
import kotlin.test.assertEquals

class PlayerVolumeTest {
    private val player = js(
        """({
            v: 0.6, m: false,
            volume: function (x) { if (x === undefined) return this.v; this.v = x },
            muted: function (x) { if (x === undefined) return this.m; this.m = x }
        })""",
    ).unsafeCast<VjsPlayer>()

    @Test
    fun changesInSteps() {
        assertEquals(65, player.changeVolume(1))
        assertEquals(60, player.changeVolume(-1))
        assertEquals(0, player.changeVolume(-20))
        assertEquals(0f, player.volume())
    }

    @Test
    fun keepsTheVolumeWhileMuted() {
        player.muted(true)
        assertEquals(0, player.changeVolume(-1))
        assertEquals(true, player.muted())
        assertEquals(0.6, player.volume().toDouble())
    }

    @Test
    fun getsLouderFromSilence() {
        player.muted(true)
        assertEquals(5, player.changeVolume(1))
        assertEquals(false, player.muted())
    }
}
