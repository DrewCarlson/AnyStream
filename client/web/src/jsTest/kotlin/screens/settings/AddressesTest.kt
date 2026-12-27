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
package anystream.screens.settings

import anystream.presentation.settings.things.ThingKind
import anystream.routing.OverviewPage
import kotlin.test.Test
import kotlin.test.assertEquals

class AddressesTest {
    @Test
    fun addressesOfTheSettings() {
        assertEquals("/settings/network#streaming.remote_max_mbps", settingsAddress("network", "streaming.remote_max_mbps"))
        assertEquals("/settings/backups/backup/a%20b.zip", thingAddress(ThingKind.BACKUP, "a b.zip"))
        assertEquals("/settings/account/api-key/new", thingAddress("account", ThingKind.API_KEY, "new"))
        assertEquals("/settings/overview", overviewAddress())
        assertEquals("/settings/overview/health", overviewAddress(OverviewPage.HEALTH))
        assertEquals("/settings/overview/files?state=problem", filesAddress("state=problem"))
        assertEquals("/settings/overview/files/a%2Fb", fileAddress("a/b"))
        assertEquals("/settings/overview/files/folders/1", folderAddress("1"))
        assertEquals("/settings/overview/files/problems/1", fileProblemAddress("1"))
        assertEquals("/settings/overview/storage", storageAddress())
        assertEquals("/settings/overview/playing/1", playingAddress("1"))
    }
}
