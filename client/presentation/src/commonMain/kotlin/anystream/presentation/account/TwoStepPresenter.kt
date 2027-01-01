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
package anystream.presentation.account

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.api.TwoStepApiClient
import anystream.models.api.TwoStepError.Reason
import anystream.models.api.TwoStepResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The user can try again after these, the others mean that something has changed. */
private val RETRY_REASONS = setOf(Reason.WRONG_PASSWORD, Reason.WRONG_CODE, Reason.TOO_MANY_ATTEMPTS)

@Composable
internal fun twoStepModel(client: TwoStepApiClient): TwoStepModel {
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<TwoStepState?>(null) }
    var hasPassword by remember { mutableStateOf<Boolean?>(null) }
    var isBusy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    suspend fun load() {
        state = try {
            val status = client.getStatus()
            hasPassword = status?.isAvailable
            when {
                status == null || !status.isAvailable -> null
                status.isEnabled -> TwoStepState.On(status.recoveryCodesLeft)
                else -> TwoStepState.Off
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            TwoStepState.FailedToLoad
        }
    }

    fun launchOnce(block: suspend () -> Unit) {
        if (isBusy) return
        isBusy = true
        error = null
        scope.launch {
            try {
                block()
            } finally {
                isBusy = false
            }
        }
    }

    fun <T> change(
        request: suspend () -> TwoStepResult<T>,
        onDone: suspend (T) -> Unit,
    ) = launchOnce {
        try {
            when (val result = withContext(NonCancellable) { request() }) {
                is TwoStepResult.Done -> {
                    onDone(result.value)
                }

                is TwoStepResult.Refused -> {
                    error = result.error.message
                    if (result.error.reason !in RETRY_REASONS) load()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            error = "Couldn't update two-step login. Try again."
        }
    }

    LaunchedEffect(Unit) { load() }

    return TwoStepModel(
        state = state,
        hasPassword = hasPassword,
        isBusy = isBusy,
        error = error,
        onRetry = { launchOnce { load() } },
        onStartSetup = { password ->
            change({ client.startSetup(password) }) { state = TwoStepState.Confirming(it.secret, it.uri) }
        },
        onConfirmSetup = { code ->
            change({ client.confirmSetup(code) }) { state = TwoStepState.RecoveryCodes(it.codes) }
        },
        onClose = { launchOnce { load() } },
        onReplaceRecoveryCodes = { password ->
            change({ client.replaceRecoveryCodes(password) }) { state = TwoStepState.RecoveryCodes(it.codes) }
        },
        onDisable = { password -> change({ client.disable(password) }) { load() } },
    )
}
