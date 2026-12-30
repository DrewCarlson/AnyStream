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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.api.SwitchProfileResult
import anystream.models.api.Profile
import anystream.presentation.app.SignOutModel
import anystream.presentation.core.Presenter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

data class ProfilesScreenProps(
    /** Has to leave everything of the user before. */
    val onSwitched: () -> Unit,
    val onManageClicked: () -> Unit = {},
    /** Null when the app is open already. */
    val start: StartProps? = null,
)

class StartProps(
    val signOut: SignOutModel,
    /** Runs a switch to somebody else than the last user. */
    val onSwitch: suspend (switch: suspend () -> SwitchProfileResult) -> SwitchProfileResult,
)

/** Then the last known profiles have to do. */
private val START_TIMEOUT = 10.seconds

private const val START_FAILURE = "Couldn't reach your server. It's needed once on this device to check for a PIN."
private const val OWN_PIN_HINT = "You need it to switch back to yourself, and others can't open your profile without it."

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
        val start = props.start
        var loadedProfiles by remember { mutableStateOf<List<Profile>?>(null) }
        val known by client.household.known.collectAsState()
        val profiles = when {
            start == null -> loadedProfiles
            else -> known?.takeIf { it.userId == currentUserId }?.profiles?.ifEmpty { null }
        }
        var failure by remember { mutableStateOf<String?>(null) }
        var message by remember { mutableStateOf<String?>(null) }
        var isSwitching by remember { mutableStateOf(false) }
        var pinFor by remember { mutableStateOf<Profile?>(null) }
        // What the user wanted to do before they had to choose their own PIN.
        var onOwnPin by remember { mutableStateOf<((pin: String) -> Unit)?>(null) }
        var ownPinError by remember { mutableStateOf<String?>(null) }
        var pinError by remember { mutableStateOf<String?>(null) }

        LaunchedEffect(loads) {
            failure = null
            try {
                if (start != null) {
                    // It also opens the app when nothing has to be asked any more.
                    withTimeout(START_TIMEOUT) { client.household.getProfiles() }
                } else {
                    loadedProfiles = client.household.getProfiles()
                    if (loadedProfiles == null) failure = "Update your server to use profiles."
                }
            } catch (_: TimeoutCancellationException) {
                failure = START_FAILURE
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                failure = if (start == null) "Couldn't load the profiles." else START_FAILURE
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
                    val result = when {
                        start != null && profile.user.id == currentUserId -> {
                            if (pin == null) client.household.enter() else client.household.confirmPin(pin)
                        }

                        else -> {
                            val switch = suspend {
                                client.household.switchProfile(profile.user.id, pin).also {
                                    if (it == SwitchProfileResult.Switched) props.onSwitched()
                                }
                            }
                            withContext(NonCancellable) { if (start == null) switch() else start.onSwitch(switch) }
                        }
                    }
                    val error = result.failure(profile)
                    val needsPin = result == SwitchProfileResult.WrongPin || result is SwitchProfileResult.TooManyAttempts ||
                        (result == SwitchProfileResult.Unreachable && pin != null)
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

        // Nobody else can be chosen.
        val onlyProfile = profiles?.singleOrNull()?.takeIf { start != null && it.hasPin }
        LaunchedEffect(onlyProfile != null) { onlyProfile?.let(::choose) }

        val loaded = profiles
        val owner = loaded?.find { it.user.id == currentUserId && !it.user.isManaged && it.addedTo == null }

        fun setOwnPin(
            pin: String,
            onSet: () -> Unit,
        ) {
            if (isSwitching || owner == null) return
            isSwitching = true
            ownPinError = null
            scope.launch {
                val isSet = try {
                    // It may have been set on another device since, and would be replaced.
                    val latest = client.household.getProfiles().orEmpty()
                    if (latest.any { it.user.id == owner.user.id && it.hasPin }) {
                        loadedProfiles = latest
                        onOwnPin = null
                        message = "${owner.user.displayName} already has a PIN."
                        false
                    } else {
                        withContext(NonCancellable) { client.household.setPin(owner.user.id, pin) }
                        true
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    ownPinError = "Couldn't save your change. Try again."
                    false
                }
                isSwitching = false
                if (isSet) {
                    onOwnPin = null
                    loadedProfiles = loadedProfiles?.map { if (it.user.id == owner.user.id) Profile(owner.user, hasPin = true) else it }
                    onSet()
                }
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
                message = message ?: failure.takeIf { start == null },
                onSelect = { profile ->
                    when {
                        isSwitching -> {}

                        profile.user.id == currentUserId -> {
                            if (start == null) props.onSwitched() else choose(profile)
                        }

                        owner?.hasPin == false && owner.mustHavePin -> {
                            ownPinError = null
                            onOwnPin = { pin -> setOwnPin(pin) { choose(profile) } }
                        }

                        else -> {
                            choose(profile)
                        }
                    }
                },
                onMessageShown = { if (message != null) message = null else failure = null },
                ownPin = onOwnPin?.let { onConfirm ->
                    owner?.let { PinPrompt(it, ownPinError, OWN_PIN_HINT, onConfirm, onDismiss = { onOwnPin = null }) }
                },
                onManage = props.onManageClicked.takeIf {
                    start == null && loaded.any { it.user.id == currentUserId && !it.user.isManaged }
                },
                signOut = start?.signOut,
            )

            currentFailure != null -> ProfilesScreenModel.LoadingFailed(currentFailure, onRetry = { loads += 1 }, start?.signOut)

            else -> ProfilesScreenModel.Loading(start?.signOut)
        }
    }
}
