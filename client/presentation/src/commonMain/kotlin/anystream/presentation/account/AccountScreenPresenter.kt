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
package anystream.presentation.account

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.models.api.ApiKeyInfo
import anystream.models.api.UserDevice
import anystream.presentation.core.Presenter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.seconds

data object AccountScreenProps

@SingleIn(AppScope::class)
@Inject
class AccountScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<AccountScreenProps, AccountScreenModel> {
    @Composable
    override fun model(props: AccountScreenProps): AccountScreenModel {
        val scope = rememberCoroutineScope()
        val hasPassword = remember { client.user.authedUser()?.isManaged != true }
        var loads by remember { mutableIntStateOf(0) }
        var devices by remember { mutableStateOf<List<UserDevice>?>(null) }
        var hasFailedToLoad by remember { mutableStateOf(false) }
        var isRemoving by remember { mutableStateOf(false) }
        var hasFailedToSignOut by remember { mutableStateOf(false) }
        var apiKeys by remember { mutableStateOf<List<ApiKeyInfo>?>(null) }
        var hasFailedToRevoke by remember { mutableStateOf(false) }
        var isChangingPassword by remember { mutableStateOf(false) }
        var passwordResult by remember { mutableStateOf<PasswordResult?>(null) }

        LaunchedEffect(loads) {
            hasFailedToLoad = false
            launch {
                try {
                    apiKeys = client.user.getApiKeys()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // Older servers have none.
                }
            }
            try {
                devices = client.user.getDevices()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                hasFailedToLoad = true
            }
        }

        fun remove(
            onFailure: () -> Unit,
            request: suspend () -> Unit,
        ) {
            if (isRemoving) return
            isRemoving = true
            hasFailedToSignOut = false
            hasFailedToRevoke = false
            scope.launch {
                try {
                    // Leaving the screen must not keep a lost device or key working.
                    withContext(NonCancellable) { request() }
                    loads += 1
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    onFailure()
                } finally {
                    isRemoving = false
                }
            }
        }

        fun signOut(request: suspend () -> Unit) = remove(onFailure = { hasFailedToSignOut = true }, request)

        return AccountScreenModel(
            devices = devices,
            hasFailedToLoad = hasFailedToLoad,
            hasFailedToSignOut = hasFailedToSignOut,
            hasPassword = hasPassword,
            apiKeys = apiKeys,
            hasFailedToRevoke = hasFailedToRevoke,
            isChangingPassword = isChangingPassword,
            passwordResult = passwordResult,
            twoStep = twoStepModel(client.twoStep),
            scrobbling = scrobblingModel(client.scrobbling, loads),
            onRetry = { loads += 1 },
            onSignOutDevice = { device -> signOut { client.user.signOutDevice(device.id) } },
            onSignOutOthers = { signOut { client.user.signOutOtherDevices() } },
            onRevokeApiKey = { key -> remove(onFailure = { hasFailedToRevoke = true }) { client.user.deleteApiKey(key.id) } },
            onChangePassword = { currentPassword, newPassword ->
                if (!isChangingPassword) {
                    isChangingPassword = true
                    passwordResult = null
                    scope.launch {
                        try {
                            passwordResult = withContext(NonCancellable) { changePassword(currentPassword, newPassword) }
                            // It signs out all other devices.
                            if (passwordResult?.isChanged == true) loads += 1
                        } finally {
                            isChangingPassword = false
                        }
                    }
                }
            },
        )
    }

    private suspend fun changePassword(
        currentPassword: String,
        newPassword: String,
    ): PasswordResult {
        return try {
            val user = checkNotNull(client.user.authedUser())
            val error = client.user.updateUser(user.id, user.displayName, newPassword, currentPassword)
            when (error) {
                null -> PasswordResult("Your password was changed. All other devices were signed out.", isChanged = true)
                else -> PasswordResult(error.passwordError.message)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val response = (e as? AnyStreamClientException)?.response
            val retryAfter = response?.headers?.get(HttpHeaders.RetryAfter)?.toIntOrNull()
            PasswordResult(
                if (response?.status == HttpStatusCode.TooManyRequests) {
                    tooManyAttemptsMessage((retryAfter ?: 60).seconds)
                } else {
                    "Your password could not be changed."
                },
            )
        }
    }
}
