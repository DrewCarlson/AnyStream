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
package anystream.presentation.settings.things

import androidx.compose.runtime.Composable
import anystream.client.AnyStreamClient
import anystream.models.UserPublic
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/** Users who can't ask to join their household anymore. */
@ContributesIntoMap(AppScope::class)
@ThingKindKey(ThingKind.BLOCKED)
@SingleIn(AppScope::class)
@Inject
class BlockedUsersPresenter(
    private val client: AnyStreamClient,
) : ThingsPresenter {
    @Composable
    override fun model(props: ThingsProps): ThingsModel {
        val state = rememberThings(props, gone = "This user isn't blocked.") { client.household.getBlocked() }
        val blocked = state.content
        state.CloseWhenMissing(props, isKnown = false, gone = "This user isn't blocked.")
        val model = state.toModel(
            props = props,
            items = blocked?.map { state.item(it) },
            emptyTitle = "No blocked users",
            emptyText = "They can't ask you to join their household.",
            add = null,
        )
        // Most users never block anybody.
        return if (blocked.isNullOrEmpty()) model.copy(isForbidden = true) else model
    }

    private fun ThingsState<List<UserPublic>>.item(user: UserPublic) =
        ThingItem(
            id = user.id.value,
            title = user.displayName,
            text = null,
            icon = "person",
            person = user,
            actions = listOf(
                ThingAction("unblock-${user.id.value}", "Unblock", isBusy = isBusy("unblock-${user.id.value}")) {
                    runExplained("unblock-${user.id.value}") {
                        client.household.unblock(user.id)
                        tell("${user.displayName} unblocked")
                    }
                },
            ),
            canOpen = false,
        )
}
