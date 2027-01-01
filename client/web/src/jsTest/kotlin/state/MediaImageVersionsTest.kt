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
package anystream.state

import anystream.models.ImageType
import anystream.models.MetadataId
import anystream.models.api.Notification
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.renderComposable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MediaImageVersionsTest {
    @Test
    fun theClockOfTheBrowserDoesNotHideNewPictures() =
        runTest {
            val root = document.createElement("div")
            val versions = MediaImageVersions()
            val composition = renderComposable(root) {
                Text(listOf("changed", "other").map { versions.version(MetadataId(it), ImageType.POSTER) }.joinToString(" "))
            }

            fun shown() = root.textContent.orEmpty().split(' ')
            assertEquals(listOf("0", "0"), shown())
            versions.reconnect()
            waitUntil { shown().last() != "0" }
            val reconnected = shown().last()
            assertTrue(reconnected.toLong() > 2)

            listOf(1L, 2L).forEach { version ->
                versions.apply(Notification.MediaImageChanged(MetadataId("changed"), ImageType.POSTER, version))
                waitUntil { shown().first() == version.toString() }
                assertEquals(listOf(version.toString(), reconnected), shown())
            }
            composition.dispose()
        }
}
