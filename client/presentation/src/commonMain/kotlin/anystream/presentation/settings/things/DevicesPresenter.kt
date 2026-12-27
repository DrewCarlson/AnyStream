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
import anystream.models.api.UserDevice
import anystream.presentation.account.details
import anystream.presentation.account.knownName
import anystream.presentation.account.title
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.time.Clock

private const val GONE = "This device is already signed out."

private class LoadedDevices(
    val devices: List<UserDevice>,
)

/** Where the user is signed in. */
@ContributesIntoMap(AppScope::class)
@ThingKindKey(ThingKind.DEVICE)
@SingleIn(AppScope::class)
@Inject
class DevicesPresenter(
    private val client: AnyStreamClient,
) : ThingsPresenter {
    @Composable
    override fun model(props: ThingsProps): ThingsModel {
        val state = rememberThings(props, GONE) { LoadedDevices(client.user.getDevices()) }
        val devices = state.content?.devices
        val device = devices?.find { it.id == props.openId }
        state.CloseWhenMissing(props, isKnown = device != null, GONE)
        return state.toModel(
            props = props,
            items = devices?.map { state.item(it) },
            emptyTitle = "No devices",
            emptyText = "Devices that you sign in on are shown here.",
            add = null,
            actions = listOfNotNull(state.signOutOthers().takeIf { devices.orEmpty().any { !it.isCurrent } }),
            open = device?.let { state.page(it) },
        )
    }

    private fun ThingsState<LoadedDevices>.item(device: UserDevice) =
        ThingItem(
            id = device.id,
            title = device.title,
            text = device.details(Clock.System.now()),
            icon = "laptop",
            actions = listOfNotNull(signOut(device)),
            words = listOfNotNull(device.client, device.profileName),
        )

    private fun ThingsState<LoadedDevices>.page(device: UserDevice): ThingPage {
        val signOut = signOut(device)
        val facts = listOfNotNull(
            device.client.takeIf { device.name != null }?.let { ThingRow.Info("App", it) },
            device.profileName?.let { ThingRow.Info("Profile", it) },
            ThingRow.Info("Signed in", device.signedInAt.toDayAndTime().replaceFirstChar(Char::uppercase)),
            when {
                device.isCurrent -> ThingRow.Info("Last used", "This device")
                else -> device.lastSeenAt?.let { ThingRow.Info("Last used", it.toDayAndTime().replaceFirstChar(Char::uppercase)) }
            },
        )
        return ThingPage(
            id = device.id,
            title = device.title,
            text = device.details(Clock.System.now()),
            icon = "laptop",
            groups = listOfNotNull(ThingGroup(null, null, facts), signOut?.let { dangerGroup(it) }),
            question = question,
            actions = listOfNotNull(signOut),
        )
    }

    /** Null for this device, which has its own way to sign out. */
    private fun ThingsState<LoadedDevices>.signOut(device: UserDevice): ThingAction? {
        if (device.isCurrent) return null
        return ThingAction("sign-out", "Sign out", icon = "box-arrow-right", isDangerous = true) {
            ask("Sign out ${device.knownName ?: "this device"}?", "To use it again, you have to sign in there.", "Sign out") {
                client.user.signOutDevice(device.id)
                close(listOfNotNull("Signed out", device.knownName).joinToString(" "))
            }
        }
    }

    private fun ThingsState<LoadedDevices>.signOutOthers() =
        ThingAction("sign-out-others", "Sign out all others", icon = "box-arrow-right", isDangerous = true) {
            ask("Sign out all other devices?", "You stay signed in on this one.", "Sign out") {
                client.user.signOutOtherDevices()
                tell("Signed out all other devices")
            }
        }
}
