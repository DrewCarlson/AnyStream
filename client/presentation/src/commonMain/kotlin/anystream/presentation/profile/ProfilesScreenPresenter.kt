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
package anystream.presentation.profile

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.api.SwitchProfileResult
import anystream.models.Permission
import anystream.models.api.Profile
import anystream.presentation.core.Presenter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZoneContext

data class ProfilesScreenProps(
    /** Has to leave everything of the user before. */
    val onSwitched: () -> Unit,
    /** Of this device. */
    val zoneId: String = TimeZoneContext.System.currentTimeZone().id,
)

private const val OWN_PIN_HINT = "You need it to switch back to yourself, and others can't open your profile without it."

/**
 * @property profile null for a new one.
 * @property ownPin for a new one, when the user has none yet.
 */
private class Editing(
    val profile: Profile?,
    val ownPin: String? = null,
)

/** @property ownPin like [Editing.ownPin]. */
private class AddingAccount(
    val ownPin: String?,
)

@SingleIn(AppScope::class)
@Inject
class ProfilesScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<ProfilesScreenProps, ProfilesScreenModel> {
    @Composable
    override fun model(props: ProfilesScreenProps): ProfilesScreenModel {
        val scope = rememberCoroutineScope()
        val currentUserId = remember { client.user.authedUser()?.id }
        var loads by remember { mutableIntStateOf(0) }
        var profiles by remember { mutableStateOf<List<Profile>?>(null) }
        var failure by remember { mutableStateOf<String?>(null) }
        var message by remember { mutableStateOf<String?>(null) }
        var isSwitching by remember { mutableStateOf(false) }
        var pinFor by remember { mutableStateOf<Profile?>(null) }
        var viewingTimeFor by remember { mutableStateOf<Profile?>(null) }
        var editing by remember { mutableStateOf<Editing?>(null) }
        var addingAccount by remember { mutableStateOf<AddingAccount?>(null) }
        // What the user wanted to do before they had to choose their own PIN.
        var onOwnPin by remember { mutableStateOf<((pin: String) -> Unit)?>(null) }
        var ownPinError by remember { mutableStateOf<String?>(null) }
        var pinError by remember { mutableStateOf<String?>(null) }

        LaunchedEffect(loads) {
            failure = null
            try {
                profiles = client.household.getProfiles()
                if (profiles == null) failure = "Update your server to use profiles."
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                failure = "Couldn't load the profiles."
            }
        }

        fun switchTo(
            profile: Profile,
            pin: String?,
        ) {
            if (isSwitching) return
            isSwitching = true
            pinError = null
            scope.launch {
                try {
                    // This scope ends with the user, but the screens of the next one have to be opened.
                    val result = withContext(NonCancellable) {
                        client.household.switchProfile(profile.user.id, pin).also {
                            if (it == SwitchProfileResult.Switched) props.onSwitched()
                        }
                    }
                    val error = result.failure(profile)
                    val needsPin = result == SwitchProfileResult.WrongPin || result is SwitchProfileResult.TooManyAttempts
                    when {
                        // It was set after the profiles were loaded.
                        needsPin && pin == null -> {
                            pinFor = profile
                        }

                        needsPin -> {
                            pinError = error
                        }

                        else -> {
                            pinFor = null
                            message = error
                            if (result == SwitchProfileResult.NotFound || result == SwitchProfileResult.OwnPinRequired) loads += 1
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    pinFor = null
                    message = "Couldn't switch to ${profile.user.displayName}."
                } finally {
                    isSwitching = false
                }
            }
        }

        fun choose(profile: Profile) {
            if (profile.hasPin) {
                pinError = null
                pinFor = profile
            } else {
                switchTo(profile, pin = null)
            }
        }

        val loaded = profiles
        val owner = loaded?.find { it.user.id == currentUserId && !it.user.isManaged && it.addedTo == null }
        val canOnlyWatch = remember { client.user.userPermissions().all { it == Permission.ViewCollection } }

        fun setOwnPin(
            pin: String,
            onSet: () -> Unit,
        ) {
            if (isSwitching || owner == null) return
            isSwitching = true
            ownPinError = null
            scope.launch {
                val isSet = try {
                    withContext(NonCancellable) { client.household.setPin(owner.user.id, pin) }
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    ownPinError = NOT_SAVED
                    false
                }
                isSwitching = false
                if (isSet) {
                    onOwnPin = null
                    profiles = profiles?.map { if (it.user.id == owner.user.id) Profile(owner.user, hasPin = true) else it }
                    onSet()
                }
            }
        }

        /** A new profile also needs the PIN of the user, which is only set together with it. */
        fun add(open: (ownPin: String?) -> Unit) {
            if (owner?.hasPin != false) return open(null)
            ownPinError = null
            onOwnPin = { pin ->
                onOwnPin = null
                open(pin)
            }
        }

        val viewingTime = viewingTimeFor?.let {
            produceViewingTime(client, it, hasOwnerPin = owner?.hasPin != false, onClose = { viewingTimeFor = null }, props.zoneId)
        }
        val editor = editing?.let { current ->
            key(current) {
                val id = current.profile?.user?.id
                produceProfileEditor(
                    client = client,
                    profile = loaded?.find { it.user.id == id } ?: current.profile,
                    ownPin = current.ownPin,
                    isOwn = id != null && id == currentUserId,
                    pinReason = current.profile?.let { pinReason(it, loaded.orEmpty().size, canOnlyWatch) },
                    onChange = { loads += 1 },
                    onFailure = { message = it },
                    // Another one can be open when a change is finished.
                    onClose = { if (editing === current) editing = null },
                )
            }
        }
        val addAccount = addingAccount?.let { current ->
            key(current) {
                produceAddAccount(
                    client = client,
                    ownPin = current.ownPin,
                    onAdded = { loads += 1 },
                    onClose = { if (addingAccount === current) addingAccount = null },
                )
            }
        }
        val currentFailure = failure
        return when {
            loaded != null -> ProfilesScreenModel.Loaded(
                profiles = loaded,
                currentUserId = currentUserId,
                isSwitching = isSwitching,
                pinPrompt = pinFor?.let { profile ->
                    PinPrompt(
                        profile = profile,
                        error = pinError,
                        onConfirm = { switchTo(profile, it) },
                        onDismiss = { pinFor = null },
                    )
                },
                message = message ?: failure,
                onSelect = { profile ->
                    when {
                        isSwitching -> {}

                        profile.user.id == currentUserId -> {
                            props.onSwitched()
                        }

                        owner?.hasPin == false -> {
                            ownPinError = null
                            onOwnPin = { pin -> setOwnPin(pin) { choose(profile) } }
                        }

                        else -> {
                            choose(profile)
                        }
                    }
                },
                onReload = { loads += 1 },
                onMessageShown = { if (message != null) message = null else failure = null },
                viewingTime = viewingTime,
                onShowViewingTime = { profile: Profile -> viewingTimeFor = profile }
                    .takeIf { owner != null && loaded.any { it.user.isManaged } },
                ownPin = onOwnPin?.let { onConfirm ->
                    owner?.let { PinPrompt(it, ownPinError, OWN_PIN_HINT, onConfirm, onDismiss = { onOwnPin = null }) }
                },
                editor = editor,
                onEdit = { editing = Editing(it) },
                addAccount = addAccount,
                canOnlyWatch = canOnlyWatch,
                onAdd = { add { editing = Editing(profile = null, ownPin = it) } },
                onAddAccount = { add { addingAccount = AddingAccount(it) } },
            )

            currentFailure != null -> ProfilesScreenModel.LoadingFailed(currentFailure, onRetry = { loads += 1 })

            else -> ProfilesScreenModel.Loading
        }
    }
}
