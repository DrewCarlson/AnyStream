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

import anystream.models.Permission
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

private const val OVERVIEW = "/settings/overview"
private const val FILES = "$OVERVIEW/files"

class OldAddressesTest {
    private val everything = setOf(Permission.Global)

    private fun move(
        address: String,
        permissions: Set<Permission> = everything,
    ): String? {
        val path = address.substringBefore('#')
        return newAddress(
            path = path.substringBefore('?'),
            search = path.removePrefix(path.substringBefore('?')),
            hash = address.removePrefix(path),
            permissions = permissions,
        )
    }

    private val moved = mapOf(
        "/settings/server" to OVERVIEW,
        "/settings/dashboard" to OVERVIEW,
        "/settings/server/playing/1" to "$OVERVIEW/playing/1",
        "/settings/dashboard/playing/1" to "$OVERVIEW/playing/1",
        "/settings/activity" to "$OVERVIEW/activity",
        "/settings/library" to "/settings/libraries",
        "/settings/library/items" to FILES,
        "/settings/library/items/a%2Fb" to "$FILES/a%2Fb",
        "/settings/library/folders" to FILES,
        "/settings/library/problems" to FILES,
        "/settings/library/folders/1" to "$FILES/folders/1",
        "/settings/library/problems/1" to "$FILES/problems/1",
        "/settings/library/storage" to "$OVERVIEW/storage",
        "/settings/conversion" to "/settings/transcoding",
        "/settings/prepared" to "/settings/transcoding",
        "/settings/conversion/hardware" to "/settings/transcoding#hardware.enabled",
        "/settings/maintenance" to "$OVERVIEW/health",
        "/settings/maintenance#backups" to "/settings/backups",
        "/settings/advanced" to "/settings",
        "/settings/import" to "/settings/backups#import",
        "/settings/system" to "/settings",
        "/settings/history" to "/history",
        "/settings/history/stats" to "/history/stats",
        "/problems" to "$OVERVIEW/problems",
        "/admin" to "/settings/libraries",
        "/admin/settings" to "/settings",
        "/requests" to "/downloads",
    )

    @Test
    fun everyPageOfEarlierVersionsIsFound() {
        moved.forEach { (old, new) -> assertEquals(new, move(old), old) }
    }

    @Test
    fun queriesAndPlacesAreKept() {
        assertEquals("$FILES?state=problem", move("/settings/library/items?state=problem"))
        assertEquals("$OVERVIEW/activity#later", move("/settings/activity#later"))
        assertEquals("$FILES/folders/1?run=2#top", move("/settings/library/folders/1?run=2#top"))
        assertEquals("/settings/transcoding?a=b#hardware.enabled", move("/settings/conversion/hardware?a=b#cards"))
        assertEquals("/settings/libraries", move("/settings/library?tab=folders"))
    }

    @Test
    fun nobodyIsLedToAPageThatOnlyRefuses() {
        val viewer = setOf(Permission.ViewCollection)
        val own = mapOf(
            "/settings/history" to "/history",
            "/settings/history/stats" to "/history/stats",
            "/problems" to "/settings/help",
            "/requests" to "/downloads",
        )
        moved.keys.forEach { assertEquals(own[it] ?: "/settings", move(it, viewer), it) }

        val librarian = setOf(Permission.ManageCollection)
        assertEquals("$OVERVIEW/optimized", move("/settings/conversion", librarian))
        assertEquals("$OVERVIEW/problems", move("/problems", librarian))
        assertEquals("/settings/libraries", move("/settings/library", librarian))
        listOf("/settings/maintenance", "/settings/import", "/settings/server/playing/1").forEach {
            assertEquals("/settings", move(it, librarian), it)
        }

        val technician = setOf(Permission.ConfigureSystem)
        assertEquals("/settings/transcoding", move("/settings/prepared", technician))
        assertEquals("$OVERVIEW/health", move("/settings/maintenance", technician))
        assertEquals("/settings", move("/settings/library/items/1", technician))
    }

    @Test
    fun pagesThatStillExistStay() {
        listOf(
            "/settings",
            "/settings/account",
            "/settings/libraries",
            "/settings/libraries/library/1",
            "/settings/downloads",
            "$FILES/1",
            "/history",
            "/home",
            "/library/server",
            "/",
        ).forEach { assertNull(move(it), it) }
    }

    /** A second redirect would show an empty page in between. */
    @Test
    fun newAddressesAreFinal() {
        moved.values.forEach { assertNull(move(it), it) }
    }
}
