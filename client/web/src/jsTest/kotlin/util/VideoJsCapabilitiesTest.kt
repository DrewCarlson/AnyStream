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

import anystream.answerLikeSafari
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.promise
import kotlin.test.Test
import kotlin.test.assertEquals

class VideoJsCapabilitiesTest {
    // The answers are cached for the whole page, so every test that asks has to get the same ones.
    @Test
    fun reportsOnlyTheLabelsThatPlay() =
        MainScope().promise {
            answerLikeSafari()
            val formats = videoJsCapabilities().direct.single { "mp4" in it.containers }.video
            val tags = formats.groupBy({ it.codec to it.maxBitDepth }, { it.codecTags })
            assertEquals(listOf<Set<String>?>(setOf("avc1")), tags["h264" to 8])
            assertEquals(listOf<Set<String>?>(setOf("avc1")), tags["h264" to 10])
        }
}
