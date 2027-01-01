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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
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
        val isManaged = remember { client.user.authedUser()?.isManaged == true }
        val twoStep = twoStepModel(client.twoStep)
        var isChangingPassword by remember { mutableStateOf(false) }
        var passwordResult by remember { mutableStateOf<PasswordResult?>(null) }

        return AccountScreenModel(
            hasPassword = !isManaged && twoStep.hasPassword != false,
            isChangingPassword = isChangingPassword,
            passwordResult = passwordResult,
            twoStep = twoStep,
            scrobbling = scrobblingModel(client.scrobbling),
            onChangePassword = { currentPassword, newPassword ->
                if (!isChangingPassword) {
                    isChangingPassword = true
                    passwordResult = null
                    scope.launch {
                        try {
                            passwordResult = withContext(NonCancellable) { changePassword(currentPassword, newPassword) }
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
                null -> PasswordResult("Password changed. Your other devices were signed out.", isChanged = true)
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
                    "Couldn't change your password. Try again."
                },
            )
        }
    }
}
