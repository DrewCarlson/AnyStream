/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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

import anystream.models.MetadataId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class MomentLinksTest {
    @Test
    fun aLinkKeepsTheSecond() {
        val link = momentLink(MetadataId("a"), 754_900.milliseconds)
        assertEquals("/media/a?t=754", link.substringAfter("//").dropWhile { it != '/' })
        assertEquals(754.seconds, parseMoment("?" + link.substringAfter('?')))
        assertEquals(5.seconds, parseMoment("?group=b&t=5"))
    }

    @Test
    fun anythingElseIsIgnored() {
        listOf("", "?", "?t=", "?t=0", "?t=-5", "?t=1:30", "?t=99999999", "?time=5").forEach { assertNull(parseMoment(it), it) }
    }
}
