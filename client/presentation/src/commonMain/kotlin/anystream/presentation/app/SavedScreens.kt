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
package anystream.presentation.app

import anystream.client.json
import anystream.models.UserId
import anystream.routing.Routes
import kotlinx.serialization.Serializable

/** The open screens of a user, to return to them after the system has ended the app. */
@Serializable
internal data class SavedScreens(
    val userId: UserId,
    /** Of each tab, which is the first screen in it. The selected tab comes first. */
    val stacks: List<List<Routes>>,
) {
    fun encode(): String = json.encodeToString(this)

    fun toOpenScreens() = OpenScreens(stacks.first().first(), stacks.associateBy { it.first() })

    companion object {
        /** Null when there is nothing to return to. The player and the camera don't start again by themselves. */
        fun of(
            userId: UserId?,
            screens: OpenScreens,
        ): SavedScreens? {
            if (userId == null || !Routes.isTab(screens.tab)) return null
            val stacks = listOf(screens.stack) + (screens.stacks - screens.tab).values
            return SavedScreens(userId, stacks.map { stack -> stack.filterNot { it is Routes.Player || it == Routes.PairingScanner } })
        }

        /** Null when another version of the app has saved it. */
        fun decode(text: String): SavedScreens? =
            runCatching { json.decodeFromString<SavedScreens>(text) }
                .getOrNull()
                ?.takeIf { saved ->
                    saved.stacks.isNotEmpty() && saved.stacks.all { stack -> stack.isNotEmpty() && Routes.isTab(stack.first()) }
                }
    }
}
